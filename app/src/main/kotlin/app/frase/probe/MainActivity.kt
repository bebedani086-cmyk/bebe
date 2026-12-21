package app.frase.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/** Pick a level, start or stop the subtitles, and look back at the latest lines. */
class MainActivity : Activity() {

    private lateinit var body: LinearLayout
    private var waitingForOverlay = false
    private var note: String? = null
    private var allWords = false
    private var fromVideo = false

    private val captureRequest = 7
    private val permRequest = 8

    private val yellow = Color.rgb(255, 205, 86)
    private val dark = Color.rgb(16, 18, 24)
    private val soft = Color.rgb(160, 165, 178)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fromVideo = intent.getBooleanExtra(EXTRA_FROM_VIDEO, false)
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
            Language.load(this)
            runOnUiThread { if (!isDestroyed) render() }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fromVideo = intent.getBooleanExtra(EXTRA_FROM_VIDEO, false)
        if (fromVideo) (body.parent as ScrollView).scrollTo(0, 0)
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
        if (fromVideo && on) {
            body.addView(label("← Back to my video", 17f, yellow, 12).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setOnClickListener {
                    fromVideo = false
                    moveTaskToBack(true) // the video app is right behind
                    SubtitleService.returnToVideo()
                }
            })
            addPractice()
        }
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
        if (!(fromVideo && on)) addPractice()
        addLevels()
        addTextSize()

        addStudyList()

        val lines = Transcript.lines(this)
        if (lines.isNotEmpty()) {
            body.addView(label("Recent · tap any word", 14f, soft, 36))
            lines.takeLast(30).reversed().forEach { line ->
                body.addView(label("", 17f, Color.WHITE, 12).apply {
                    text = Language.style(line, Prefs.level(this@MainActivity))
                    explainOnTap(this, line)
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
        addCredits()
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

        body.addView(label("Colors", 14f, soft, 36))
        addColor("sin embargo", "a phrase that never changes", Language.FIXED, true)
        addColor("tengo que", "a phrase whose verb changes", Language.CHANGING, true)
        addColor("ahorrar", "a word that may be new for you", Language.NEW_WORD, false)
        addColor("casa", "everything else", Color.WHITE, false)
        body.addView(label("Tap any word in the subtitles to see what it means.", 15f, soft, 10))
    }

    private fun addPractice() {
        val data = Language.loaded ?: return
        val count = Practice.ready(this, data).size
        body.addView(label("", 19f, Color.WHITE, 16).apply {
            val title = "Practice my words"
            val sub = when (count) {
                0 -> "Nothing to review right now"
                1 -> "1 word ready"
                else -> "$count words and phrases ready"
            }
            text = SpannableString("$title\n$sub").apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, title.length, 0)
                setSpan(RelativeSizeSpan(0.78f), title.length, length, 0)
                setSpan(ForegroundColorSpan(soft), title.length, length, 0)
            }
            gravity = Gravity.CENTER
            minHeight = dp(76)
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.rgb(28, 32, 44))
                setStroke(dp(2), Language.NEW_WORD)
            }
            setOnClickListener { startActivity(Intent(this@MainActivity, PracticeActivity::class.java)) }
        })
    }

    private fun addColor(example: String, means: String, color: Int, underline: Boolean) {
        val s = SpannableString("$example   $means")
        s.setSpan(ForegroundColorSpan(color), 0, example.length, 0)
        if (underline) s.setSpan(UnderlineSpan(), 0, example.length, 0)
        body.addView(label("", 16f, soft, 8).apply { text = s })
    }

    private fun addStudyList() {
        val items = StudyList.all(this)
        body.addView(label("My words" + if (items.isEmpty()) "" else " (${items.size})", 14f, soft, 36))
        if (items.isEmpty()) body.addView(label("Tap ☆ Save on a word to keep it here.", 15f, soft, 8))
        items.take(if (allWords) items.size else 5).forEach { item ->
            val s = SpannableString("${item.text}\n${item.meaning}")
            val color = if (item.phrase == null) Language.NEW_WORD else Language.phraseColor(Language.loaded?.dictionary?.phrase(item.phrase))
            s.setSpan(ForegroundColorSpan(color), 0, item.text.length, 0)
            s.setSpan(StyleSpan(Typeface.BOLD), 0, item.text.length, 0)
            body.addView(label("", 16f, Color.rgb(215, 218, 226), 12).apply {
                text = s
                setOnClickListener { openCard { c -> if (item.phrase == null) c.showWord(item.text) else c.showPhrase(item.phrase, null) } }
            })
        }
        if (items.size > 5) {
            body.addView(label(if (allWords) "Show fewer" else "Show all ${items.size}", 15f, yellow, 8).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setOnClickListener {
                    allWords = !allWords
                    render()
                }
            })
        }
    }

    private fun openCard(fill: (WordCard) -> Unit) {
        val data = Language.loaded ?: return
        val dialog = Dialog(this)
        val card = WordCard(this, data, onClose = { dialog.dismiss() }, onChange = {})
        fill(card)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(card.view)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(min(resources.displayMetrics.widthPixels - dp(24), dp(460)), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setOnDismissListener { render() } // a word may have been saved
        dialog.show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun explainOnTap(v: TextView, line: String) {
        var x = 0f
        var y = 0f
        v.setOnTouchListener { _, e ->
            x = e.x
            y = e.y
            false
        }
        v.setOnClickListener {
            val at = v.getOffsetForPosition(x, y).coerceIn(0, max(0, line.length - 1))
            val h = Language.loaded?.highlighter ?: return@setOnClickListener
            val word = listOf(at, at - 1, at + 1).firstNotNullOfOrNull { h.wordAt(line, it) } ?: return@setOnClickListener
            openCard { it.showAt(line, word.start) }
        }
    }

    private fun addCredits() {
        body.addView(label("About the language data", 14f, soft, 40).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Credits")
                    .setMessage(CREDITS)
                    .setPositiveButton("Close", null)
                    .show()
            }
        })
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

    companion object {
        const val EXTRA_FROM_VIDEO = "from_video"
        private const val CREDITS = "Word meanings: Wiktionary (en.wiktionary.org), CC BY-SA 4.0, shortened, collected by github.com/doozan/spanish_data.\n\n" +
            "Example sentences: Tatoeba (tatoeba.org) and its contributors, CC BY 2.0 FR.\n\n" +
            "Word levels: estimated from wordfreq by Robyn Speer, CC BY-SA 4.0.\n\n" +
            "Speech recognition: Kroko ASR by Banafo, running on sherpa-onnx (Apache 2.0)."

        private val LEVELS = listOf(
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
