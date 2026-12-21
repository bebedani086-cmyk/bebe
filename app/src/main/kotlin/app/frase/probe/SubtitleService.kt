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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Listens to the video playing in another app and shows Spanish captions over it.
 * The microphone is not used and no audio leaves the phone.
 */
class SubtitleService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "app.frase.probe.STOP"
        @Volatile var running = false

        // Main thread only.
        private var current: SubtitleService? = null
        fun returnToVideo() = current?.captions?.returnToVideo()

        var appOpen = false
            set(value) {
                field = value
                current?.captions?.covered = value
            }

        private const val TAG = "Frase"
        private const val CHANNEL = "subtitles"
        private const val CHUNK = SpanishEngine.RATE / 10 // 100 ms
        private const val SILENT_CHUNKS = 60 // 6 s without any sound
        private const val CLEAR_AFTER_MS = 5000L
        private const val HINT_MS = 4000L
        private const val GEAR_MS = 6000L
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var listenThread: Thread? = null
    @Volatile private var active = false

    // Up to 10 s of sound waiting to become text. If the phone falls behind, the oldest is dropped.
    private val queue = ArrayBlockingQueue<ShortArray>(100)

    private var captions: Captions? = null
    private var ready = false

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
        current = this
        captions = Captions(this, onStop = { stopSelf() }).also { it.hint("Getting ready…", 0) }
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
            captions?.fail("Couldn’t listen to this phone’s sound (${e.javaClass.simpleName}).")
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
                if (active) main.post { captions?.fail("Lost the phone’s sound. Close this and start again.") }
                return
            }
            if (n == 0) continue
            val chunk = if (n == CHUNK) buf else buf.copyOf(n)
            silent = if (chunk.any { it > 10 || it < -10 }) 0 else silent + 1
            if (silent == SILENT_CHUNKS) main.post { if (ready) captions?.hint("No sound. Is a video playing?", HINT_MS) }
            while (!queue.offer(chunk)) queue.poll()
        }
    }

    /** Owns the speech engine from start to finish, so it is never freed while in use. */
    private fun transcribe() {
        var engine: SpanishEngine? = null
        try {
            Language.load(this)
            engine = SpanishEngine(assets) { text, done ->
                if (done) Transcript.add(this, text)
                val styled = Language.style(text, Prefs.level(this))
                main.post { captions?.show(styled, done, CLEAR_AFTER_MS) }
            }
            queue.clear() // skip what played while loading, so subtitles start in time with the video
            main.post {
                ready = true
                captions?.hint("Listening…", HINT_MS)
                captions?.showGear(GEAR_MS)
            }
            while (active) queue.poll(200, TimeUnit.MILLISECONDS)?.let { engine.accept(it) }
        } catch (e: Throwable) { // a missing native library is an Error, not an Exception
            Log.e(TAG, "subtitles failed", e)
            main.post { captions?.fail("Subtitles couldn’t start on this phone (${e.javaClass.simpleName}).") }
        } finally {
            engine?.release()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        captions?.place()
    }

    override fun onDestroy() {
        running = false
        current = null
        active = false
        runCatching { listenThread?.join(500) }
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        projection?.stop()
        projection = null
        captions?.remove()
        captions = null
        super.onDestroy()
    }
}
