package app.frase.probe

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Pick a level, start or stop the subtitles, and look back at the latest lines. */
class MainActivity : Activity() {

    private lateinit var body: LinearLayout
    private var waitingForOverlay = false
    private var note: String? = null
    private var highlighter: Highlighter? = null

    private val captureRequest = 7
    private val permRequest = 8

    private val yellow = Color.rgb(255, 205, 86)
    private val dark = Color.rgb(16, 18, 24)
    private val soft = Color.rgb(160, 165, 178)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(dark)
            fitsSystemWindows = true
            addView(body)
        })
        Thread {
            val h = Language.highlighter(this)
            runOnUiThread {
                highlighter = h
                if (!isDestroyed) render()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        SubtitleService.appOpen = true
        if (waitingForOverlay) {
            waitingForOverlay = false
            if (overlayOk) next() else note = "Turn on “Display over other apps” for Frase, so subtitles can sit on top of your videos."
        }
        render()
    }

    override fun onPause() {
        SubtitleService.appOpen = false
        super.onPause()
    }

    private val overlayOk get() = Settings.canDrawOverlays(this)
    private val audioOk get() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Asks for whatever is still missing, one thing at a time, then starts. */
    private fun next() {
        note = null
        when {
            Prefs.level(this) == 0 -> {
                note = "First choose your Spanish level."
                render()
            }
            !audioOk -> {
                val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
                requestPermissions(wanted.toTypedArray(), permRequest)
            }
            !overlayOk -> {
                waitingForOverlay = true
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            else -> {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val ask = if (Build.VERSION.SDK_INT >= 34) {
                    mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                } else {
                    mpm.createScreenCaptureIntent()
                }
                @Suppress("DEPRECATION")
                startActivityForResult(ask, captureRequest)
            }
        }
    }

    private fun stop() {
        stopService(Intent(this, SubtitleService::class.java))
        body.postDelayed({ render() }, 700)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun label(s: String, size: Float, color: Int, top: Int) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    }

    private fun render() {
        body.removeAllViews()
        val on = SubtitleService.running
        body.addView(label("Frase", 34f, Color.WHITE, 24).apply { typeface = Typeface.DEFAULT_BOLD })
        body.addView(label(if (on) "Subtitles are on. Open a video." else "Spanish subtitles for any video", 17f, soft, 4))
        body.addView(label(if (on) "Stop" else "Start subtitles", 19f, if (on) Color.WHITE else dark, 32).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(64)
            val shape = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(if (on) Color.rgb(60, 64, 78) else yellow)
            }
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 0, 0, 0)), shape, null)
            setOnClickListener { if (SubtitleService.running) stop() else next() }
        })
        note?.let { body.addView(label(it, 15f, yellow, 16)) }
        addLevels()
        addTextSize()

        val lines = Transcript.lines(this)
        if (lines.isNotEmpty()) {
            body.addView(label("Recent", 14f, soft, 40))
            lines.takeLast(30).reversed().forEach { line ->
                body.addView(label("", 17f, Color.WHITE, 12).apply {
                    text = Language.style(line, highlighter, Prefs.level(this@MainActivity))
                    setTextIsSelectable(true)
                })
            }
            body.addView(label("Clear", 15f, soft, 16).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setOnClickListener {
                    Transcript.clear(this@MainActivity)
                    render()
                }
            })
        }
    }

    private fun addLevels() {
        val level = Prefs.level(this)
        body.addView(label("My Spanish level", 14f, soft, 36))
        val row = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        LEVELS.forEachIndexed { i, (name, _) ->
            val chosen = level == i + 1
            row.addView(label(name, 17f, if (chosen) dark else Color.WHITE, 0).apply {
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minHeight = dp(48)
                isSelected = chosen
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (chosen) yellow else Color.rgb(38, 42, 54))
                }
                setOnClickListener {
                    Prefs.setLevel(this@MainActivity, i + 1)
                    note = null
                    render()
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(8) }
            })
        }
        body.addView(row)
        if (level > 0) body.addView(label(LEVELS[level - 1].second, 15f, soft, 10))

        val key = SpannableString("Useful phrase     New word")
        key.setSpan(ForegroundColorSpan(Language.CHUNK), 0, 13, 0)
        key.setSpan(UnderlineSpan(), 0, 13, 0)
        key.setSpan(ForegroundColorSpan(Language.NEW_WORD), 18, key.length, 0)
        body.addView(label("", 16f, Color.WHITE, 20).apply { text = key })
    }

    private fun addTextSize() {
        body.addView(label("Subtitle size", 14f, soft, 36))
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)).apply { topMargin = dp(4) }
        }
        val sample = label("Hola", Prefs.textSize(this).toFloat(), Color.WHITE, 0).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun step(name: String, spoken: String, steps: Int) = label(name, 18f, Color.WHITE, 0).apply {
            contentDescription = spoken
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.rgb(38, 42, 54))
            }
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(48))
            setOnClickListener {
                Prefs.changeTextSize(this@MainActivity, steps)
                sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, Prefs.textSize(this@MainActivity).toFloat())
            }
        }
        row.addView(step("A−", "Smaller subtitles", -1))
        row.addView(sample)
        row.addView(step("A+", "Bigger subtitles", 1))
        body.addView(row)
    }

    private companion object {
        val LEVELS = listOf(
            "A1" to "Beginner",
            "A2" to "Elementary: simple everyday Spanish",
            "B1" to "Intermediate: I follow clear, slow Spanish",
            "B2" to "Upper intermediate: I follow most videos",
            "C1" to "Advanced: I miss only rare words",
        )
    }

    @Deprecated("Plain Activity, no AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != captureRequest) return
        if (resultCode != RESULT_OK || data == null) {
            note = "Android asks this every time. Frase needs a yes to hear your videos."
            return
        }
        startForegroundService(
            Intent(this, SubtitleService::class.java)
                .putExtra(SubtitleService.EXTRA_CODE, resultCode)
                .putExtra(SubtitleService.EXTRA_DATA, data),
        )
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != permRequest) return
        if (audioOk) next() else note = "Frase needs the audio permission to hear your videos. If Android no longer asks, turn on Microphone for Frase in your phone’s settings."
        render()
    }
}
