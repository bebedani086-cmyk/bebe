package app.frase.probe

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Listens to the video playing in another app and shows Spanish subtitles in a floating bar.
 * The microphone is not used and no audio leaves the phone.
 */
class SubtitleService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "app.frase.probe.STOP"
        @Volatile var running = false

        private const val TAG = "Frase"
        private const val CHANNEL = "subtitles"
        private const val CHUNK = SpanishEngine.RATE / 10 // 100 ms
        private const val SILENT_CHUNKS = 60 // 6 s without any sound
        private const val CLEAR_AFTER_MS = 8000L
        private const val MAX_CHARS = 110
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var listenThread: Thread? = null
    @Volatile private var active = false

    // Up to 10 s of sound waiting to become text. If the phone falls behind, the oldest is dropped.
    private val queue = ArrayBlockingQueue<ShortArray>(100)

    private lateinit var wm: WindowManager
    private lateinit var params: WindowManager.LayoutParams
    private var bar: View? = null
    private lateinit var previous: TextView
    private lateinit var current: TextView
    private var showingText = false
    private var lastDone: String? = null
    private var ready = false
    private var failed = false

    private val clearText = Runnable {
        showingText = false
        lastDone = null
        previous.visibility = View.GONE
        hint("Listening…")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        startInForeground()
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        wm = getSystemService(WindowManager::class.java)
        showBar()
        try {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
                ?: throw IllegalStateException("no capture session")
            projection = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { stopSelf() }
                }
            }, main)
            startListening(p)
        } catch (e: Exception) {
            Log.e(TAG, "capture failed", e)
            fail("Couldn’t listen to this phone’s sound (${e.javaClass.simpleName}).")
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Subtitles", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, SubtitleService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_subtitles)
            .setContentTitle("Subtitles are on")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    /* ── Listening ── */

    @SuppressLint("MissingPermission") // granted on the main screen before this service can start
    private fun startListening(p: MediaProjection) {
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SpanishEngine.RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val smallest = AudioRecord.getMinBufferSize(SpanishEngine.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(smallest, SpanishEngine.RATE * 2))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        record = r
        r.startRecording()
        active = true
        listenThread = Thread({ listen(r) }, "frase-listen").also { it.start() }
        Thread({ transcribe() }, "frase-text").start()
    }

    private fun listen(r: AudioRecord) {
        var silent = 0
        while (active) {
            val buf = ShortArray(CHUNK)
            val n = r.read(buf, 0, CHUNK)
            if (n < 0) {
                if (active) main.post { fail("Lost the phone’s sound. Close this and start again.") }
                return
            }
            if (n == 0) continue
            val chunk = if (n == CHUNK) buf else buf.copyOf(n)
            silent = if (chunk.any { it > 10 || it < -10 }) 0 else silent + 1
            if (silent == SILENT_CHUNKS) main.post { if (!showingText && ready) hint("No sound. Is a video playing?") }
            if (silent == 0) main.post { if (!showingText && ready) hint("Listening…") }
            while (!queue.offer(chunk)) queue.poll()
        }
    }

    /** Owns the speech engine from start to finish, so it is never freed while in use. */
    private fun transcribe() {
        var engine: SpanishEngine? = null
        try {
            engine = SpanishEngine(assets) { text, done -> main.post { showText(text, done) } }
            queue.clear() // skip what played while loading, so subtitles start in time with the video
            main.post {
                ready = true
                if (!showingText) hint("Listening…")
            }
            while (active) queue.poll(200, TimeUnit.MILLISECONDS)?.let { engine.accept(it) }
        } catch (e: Throwable) { // a missing native library is an Error, not an Exception
            Log.e(TAG, "subtitles failed", e)
            main.post { fail("Subtitles couldn’t start on this phone (${e.javaClass.simpleName}).") }
        } finally {
            engine?.release()
        }
    }

    /* ── The floating bar ── */

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun barWidth() = min(resources.displayMetrics.widthPixels - dp(24), dp(520))

    private fun line(size: Float, color: Int, lines: Int) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        maxLines = lines
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBar() {
        previous = line(14f, Color.argb(150, 255, 255, 255), 2).apply { visibility = View.GONE }
        current = line(19f, Color.WHITE, 4)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(previous)
            addView(current)
        }
        val close = TextView(this).apply {
            text = "✕"
            contentDescription = "Stop subtitles"
            setTextColor(Color.argb(190, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            setOnClickListener { stopSelf() }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(4), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(220, 16, 18, 24))
            }
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        params = WindowManager.LayoutParams(
            barWidth(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(140)
        }
        var startY = 0
        var touchY = 0f
        root.setOnTouchListener { v, e -> // drag up or down
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY - (e.rawY - touchY).toInt()).coerceIn(0, max(0, resources.displayMetrics.heightPixels - v.height))
                    if (bar != null) wm.updateViewLayout(v, params)
                }
            }
            true
        }
        hint("Getting ready…")
        wm.addView(root, params)
        bar = root
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bar?.let {
            params.width = barWidth()
            params.y = min(params.y, max(0, resources.displayMetrics.heightPixels - it.height))
            wm.updateViewLayout(it, params)
        }
    }

    private fun hint(text: String) {
        if (failed || current.text.toString() == text) return
        current.text = text
        current.alpha = 0.6f
    }

    private fun fail(text: String) {
        if (bar == null) return
        main.removeCallbacks(clearText)
        previous.visibility = View.GONE
        current.text = text
        current.alpha = 1f
        failed = true
    }

    private fun showText(text: String, done: Boolean) {
        if (done) Transcript.add(this, text)
        if (bar == null || failed) return
        showingText = true
        // A new sentence has begun: move the finished one to the small line above.
        lastDone?.let {
            previous.text = tail(it)
            previous.visibility = View.VISIBLE
            lastDone = null
        }
        current.text = tail(text)
        current.alpha = 1f
        if (done) lastDone = text
        main.removeCallbacks(clearText)
        main.postDelayed(clearText, CLEAR_AFTER_MS)
    }

    /** Long sentences keep only their latest words, cut at a space. */
    private fun tail(s: String): String {
        if (s.length <= MAX_CHARS) return s
        return "…" + s.takeLast(MAX_CHARS).substringAfter(' ')
    }

    override fun onDestroy() {
        running = false
        active = false
        runCatching { listenThread?.join(500) }
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        projection?.stop()
        projection = null
        main.removeCallbacks(clearText)
        bar?.let { runCatching { wm.removeView(it) } }
        bar = null
        super.onDestroy()
    }
}
