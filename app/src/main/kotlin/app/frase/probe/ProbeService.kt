package app.frase.probe

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The test session: a floating panel over other apps + listening to what they play.
 *
 * Android only lets an app hear another app's sound when (1) the user approves a capture session
 * (the "start recording or casting" prompt) and (2) the playing app allows it — that second part is
 * exactly what this test finds out for YouTube, TikTok and Instagram. The microphone is not used.
 * Audio stays on the phone: a level meter, an optional 10-second clip the user saves, and (optional,
 * experimental) the phone's own speech recognizer for Spanish subtitles.
 */
class ProbeService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "app.frase.probe.STOP"
        @Volatile var running = false

        private const val RATE = 16_000
        private const val CHUNK = RATE / 10 // 100 ms
        private const val HEARD_DB = -50.0  // louder than this = "sound heard"
        private const val CHANNEL = "probe"
        val TAGS = listOf("YouTube", "TikTok", "Instagram", "Other")
        // Offline Spanish packs vary by phone: try Latin American first.
        private val LANGS = listOf("es-MX", "es-US", "es-419", "es-ES")
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var capturing = false

    // Last 10 seconds of audio (for "Save 10 s").
    private val ring = ShortArray(RATE * 10)
    private var ringPos = 0
    private var ringFull = false

    // Per-app listening stats for the app the user says is playing.
    @Volatile private var tag: String? = null
    private var heardMs = 0L
    private var totalMs = 0L
    private var peakDb = -120.0
    private var lastFlush = 0L

    // Overlay views.
    private lateinit var wm: WindowManager
    private var panel: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var status: TextView
    private lateinit var meterFill: View
    private lateinit var meter: FrameLayout
    private lateinit var subText: TextView
    private lateinit var subBtn: Button
    private val tagButtons = mutableMapOf<String, Button>()

    // Experimental subtitles.
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var pipeOut: OutputStream? = null
    private var subsOn = false
    private var langIndex = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        startInForeground()
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        wm = getSystemService(WindowManager::class.java)
        showPanel()
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection = mpm.getMediaProjection(code, data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { stopSelf() }
                }
            }, main)
            startCapture()
        } catch (e: Exception) {
            setStatus("Couldn’t start listening: ${e.javaClass.simpleName}. ${e.message ?: ""}", Color.rgb(255, 120, 120))
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Test session", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, ProbeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Frase test is listening")
            .setContentText("Hearing other apps’ sound for the test. Tap Stop to end.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    /* ───────────── Listening ───────────── */

    @SuppressLint("MissingPermission") // RECORD_AUDIO is requested on the main screen before the test can start
    private fun startCapture() {
        val p = projection ?: return
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(min, RATE * 2))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            setStatus("Android didn’t let the test listen (audio not initialized).", Color.rgb(255, 120, 120))
            r.release()
            return
        }
        record = r
        r.startRecording()
        capturing = true
        setStatus("Listening… play a video with sound", Color.WHITE)
        thread = Thread({ loop(r) }, "probe-capture").also { it.start() }
    }

    private fun loop(r: AudioRecord) {
        val buf = ShortArray(CHUNK)
        val bytes = ByteBuffer.allocate(CHUNK * 2).order(ByteOrder.LITTLE_ENDIAN)
        var silentFor = 0
        while (capturing) {
            val n = r.read(buf, 0, CHUNK)
            if (n <= 0) continue
            var sum = 0.0
            for (i in 0 until n) {
                val s = buf[i].toDouble()
                sum += s * s
                ring[ringPos] = buf[i]
                ringPos = (ringPos + 1) % ring.size
                if (ringPos == 0) ringFull = true
            }
            val rms = sqrt(sum / n)
            val db = if (rms < 1) -120.0 else 20 * log10(rms / 32768.0)
            val heard = db > HEARD_DB
            silentFor = if (heard) 0 else silentFor + 1
            synchronized(this) {
                if (tag != null) {
                    totalMs += 100
                    if (heard) heardMs += 100
                    peakDb = max(peakDb, db)
                }
            }
            // Feed the subtitles recognizer, if on.
            pipeOut?.let { out ->
                bytes.clear()
                for (i in 0 until n) bytes.putShort(buf[i])
                try {
                    out.write(bytes.array(), 0, n * 2)
                } catch (_: Exception) {
                    pipeOut = null
                }
            }
            val level = ((db + 60) / 60).coerceIn(0.0, 1.0)
            main.post { showLevel(level, heard, silentFor) }
            val now = System.currentTimeMillis()
            if (now - lastFlush > 3000) {
                lastFlush = now
                flushStats()
            }
        }
    }

    @Synchronized
    private fun flushStats() {
        val t = tag ?: return
        if (totalMs > 0) Results.addListening(this, t, heardMs, totalMs, peakDb)
        heardMs = 0
        totalMs = 0
        peakDb = -120.0
    }

    private fun saveClip() {
        val t = tag ?: "Untagged"
        val samples: ShortArray = if (ringFull) ShortArray(ring.size) { ring[(ringPos + it) % ring.size] } else ring.copyOfRange(0, ringPos)
        if (samples.isEmpty()) return toast("Nothing heard yet")
        val dir = File(filesDir, "clips").apply { mkdirs() }
        val f = File(dir, "clip-${t.lowercase()}-${System.currentTimeMillis()}.wav")
        FileOutputStream(f).use { out ->
            val dataLen = samples.size * 2
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt(36 + dataLen).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            h.put("data".toByteArray()).putInt(dataLen)
            out.write(h.array())
            val b = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { b.putShort(it) }
            out.write(b.array())
        }
        Results.addClip(this, f.absolutePath, t)
        toast("Saved the last ${samples.size / RATE} s ($t). Play it on the Frase test screen.")
    }

    /* ───────────── Experimental subtitles (the phone's own recognizer) ───────────── */

    private fun toggleSubs() {
        if (subsOn) stopSubs("Subtitles off") else startSubs()
    }

    private fun startSubs() {
        if (Build.VERSION.SDK_INT < 33) return showSub("Subtitles test needs Android 13 or newer.")
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return showSub("No speech recognizer on this phone.")
        subsOn = true
        subBtn.text = "Subtitles: ON"
        listenWith(LANGS[langIndex])
    }

    private fun listenWith(lang: String) {
        if (Build.VERSION.SDK_INT < 33) return
        closeRecognizer()
        val onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        val rec = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else SpeechRecognizer.createSpeechRecognizer(this)
        val pipe = ParcelFileDescriptor.createPipe()
        pipeOut = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        rec.setRecognitionListener(listener(lang, onDevice))
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        recognizer = rec
        showSub("Subtitles starting ($lang, ${if (onDevice) "on the phone" else "Google’s service"})…")
        rec.startListening(i)
    }

    private fun listener(lang: String, onDevice: Boolean) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = showSub("Subtitles ready ($lang, ${if (onDevice) "on the phone" else "Google’s service"}) — waiting for speech…")
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partial: Bundle?) {
            partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { showSub(it) }
        }
        override fun onSegmentResults(segment: Bundle) {
            segment.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                showSub(it)
                Results.addSub(this@ProbeService, tag ?: "Untagged", it)
            }
        }
        override fun onResults(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                showSub(it)
                Results.addSub(this@ProbeService, tag ?: "Untagged", it)
            }
            if (subsOn) main.postDelayed({ if (subsOn) listenWith(LANGS[langIndex]) }, 200)
        }
        override fun onEndOfSegmentedSession() {
            if (subsOn) main.postDelayed({ if (subsOn) listenWith(LANGS[langIndex]) }, 200)
        }
        override fun onError(error: Int) {
            if (!subsOn) return
            when (error) {
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (langIndex + 1 < LANGS.size) {
                        langIndex++
                        main.postDelayed({ if (subsOn) listenWith(LANGS[langIndex]) }, 200)
                    } else {
                        stopSubs("Spanish isn’t available for offline speech on this phone yet. Try: Settings → search “offline speech recognition” (or Google app → Settings → Voice → Offline speech) → download Spanish. Then try again.")
                    }
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> main.postDelayed({ if (subsOn) listenWith(LANGS[langIndex]) }, 200)
                else -> stopSubs("Subtitles stopped: ${errorName(error)} (code $error). Send me a screenshot of this.")
            }
        }
    }

    private fun errorName(e: Int) = when (e) {
        SpeechRecognizer.ERROR_AUDIO -> "audio error"
        SpeechRecognizer.ERROR_CLIENT -> "client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "missing permission"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network problem"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "speech service problem"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        else -> "unknown"
    }

    private fun stopSubs(message: String) {
        subsOn = false
        if (::subBtn.isInitialized) subBtn.text = "Subtitles: off"
        closeRecognizer()
        showSub(message)
    }

    private fun closeRecognizer() {
        runCatching { pipeOut?.close() }
        pipeOut = null
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
    }

    /* ───────────── The floating panel ───────────── */

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(235, 20, 24, 22))
            }
        }
        // Title row (drag here) + Stop.
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(TextView(this).apply {
            text = "⠿  Frase test"
            setTextColor(Color.rgb(248, 214, 142))
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(button("Stop") { stopSelf() })
        root.addView(titleRow)

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            text = "Starting…"
        }
        root.addView(status)

        meter = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(Color.argb(80, 255, 255, 255)) }
        }
        meterFill = View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(Color.rgb(140, 200, 150)) }
        }
        meter.addView(meterFill, FrameLayout.LayoutParams(0, dp(8)))
        root.addView(meter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(6); bottomMargin = dp(8) })

        root.addView(TextView(this).apply {
            text = "Which app is playing now?"
            setTextColor(Color.argb(200, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        val tags = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        TAGS.forEach { t ->
            val b = button(t) { selectTag(t) }
            tagButtons[t] = b
            tags.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tags)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Save last 10 s") { Thread { saveClip() }.start() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        subBtn = button("Subtitles: off") { toggleSubs() }
        actions.addView(subBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actions)

        subText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 4
            text = ""
        }
        root.addView(subText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        params = WindowManager.LayoutParams(
            dp(320),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }
        // Drag by the title row.
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        titleRow.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y; touchX = e.rawX; touchY = e.rawY; true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    panel?.let { wm.updateViewLayout(it, params) }
                    true
                }
                else -> false
            }
        }
        panel = root
        wm.addView(root, params)
    }

    private fun selectTag(t: String) {
        flushStats()
        tag = t
        tagButtons.forEach { (name, b) -> b.alpha = if (name == t) 1f else 0.55f }
        toast("Testing $t — play a video with sound for about 20 seconds.")
    }

    private fun showLevel(level: Double, heard: Boolean, silentFor: Int) {
        if (!::meterFill.isInitialized) return
        val w = (meter.width * level).toInt()
        meterFill.layoutParams = meterFill.layoutParams.apply { width = w }
        meterFill.requestLayout()
        val t = tag?.let { " ($it)" } ?: ""
        when {
            heard -> setStatus("✓ Hearing sound$t", Color.rgb(140, 220, 150))
            silentFor > 30 -> setStatus("No sound heard$t — is a video playing with sound? If yes, this app may block it.", Color.rgb(255, 190, 120))
            else -> setStatus("Listening…$t", Color.WHITE)
        }
    }

    private fun setStatus(text: String, color: Int) {
        main.post {
            if (::status.isInitialized) {
                status.text = text
                status.setTextColor(color)
            }
        }
    }

    private fun showSub(text: String) {
        main.post { if (::subText.isInitialized) subText.text = text }
    }

    private fun toast(text: String) {
        main.post { android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        running = false
        subsOn = false
        closeRecognizer()
        capturing = false
        runCatching { thread?.join(500) }
        flushStats()
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
        projection?.stop()
        projection = null
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        super.onDestroy()
    }
}
