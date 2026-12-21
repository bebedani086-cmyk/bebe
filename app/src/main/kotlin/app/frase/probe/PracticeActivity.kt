package app.frase.probe

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Flashcards: see the Spanish, think, check, and say whether you knew it. */
class PracticeActivity : Activity() {

    private lateinit var content: LinearLayout
    private lateinit var buttons: LinearLayout
    private val queue = ArrayDeque<Practice.Card>()
    private var total = 0
    private var done = 0

    private val yellow = Color.rgb(255, 205, 86)
    private val dark = Color.rgb(16, 18, 24)
    private val panel = Color.rgb(52, 56, 70)
    private val soft = Color.rgb(160, 165, 178)
    private val light = Color.rgb(215, 218, 226)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = column()
        buttons = column()
        setContentView(column().apply {
            setBackgroundColor(dark)
            fitsSystemWindows = true
            val inside = column().apply {
                setPadding(dp(24), dp(16), dp(24), dp(20))
                addView(ScrollView(context).apply { addView(content) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(buttons)
            }
            addView(inside, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
        Thread {
            val cards = Practice.session(this, Language.load(this))
            runOnUiThread {
                queue.addAll(cards)
                total = cards.size
                if (!isDestroyed) next()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        SubtitleService.appOpen = true
    }

    override fun onPause() {
        SubtitleService.appOpen = false
        super.onPause()
    }

    private fun next() {
        val card = queue.firstOrNull()
        if (card == null) finished() else ask(card, false)
    }

    private fun ask(card: Practice.Card, answered: Boolean) {
        content.removeAllViews()
        buttons.removeAllViews()
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(label("$done of $total learned", 15f, soft), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label("✕", 20f, light).apply {
            gravity = Gravity.CENTER
            contentDescription = "Close practice"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(row)

        val color = if (card.phrase == null) Language.NEW_WORD else Language.phraseColor(card.phrase)
        content.add(label(card.text, 34f, color).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }, 56)
        card.example?.let { e -> content.add(label(e.spanish, 19f, Color.WHITE).apply { gravity = Gravity.CENTER }, 20) }
        if (!answered) {
            buttons.add(button("Show answer", yellow, dark) { ask(card, true) }, 0)
            return
        }
        card.example?.let { e ->
            content.add(label(e.english, 16f, soft).apply {
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.ITALIC)
            }, 4)
        }
        content.add(label(card.meaning, 22f, Color.WHITE).apply { gravity = Gravity.CENTER }, 36)
        card.phrase?.let { p -> content.add(label(p.note, 16f, light).apply { gravity = Gravity.CENTER }, 12) }
        buttons.add(button("I know it", yellow, dark) {
            Practice.known(this, queue.removeFirst())
            done++
            next()
        }, 0)
        buttons.add(button("Still learning", panel, Color.WHITE) {
            // It comes back later in this session.
            queue.addLast(queue.removeFirst().also { Practice.notYet(this, it) })
            next()
        }, 10)
    }

    private fun finished() {
        content.removeAllViews()
        buttons.removeAllViews()
        content.add(label(if (total > 0) "Well done!" else "Nothing to practice yet", 30f, Color.WHITE).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }, 120)
        val text = when {
            total == 0 -> "Watch a video in Spanish with subtitles on. New words and phrases will show up here."
            total == 1 -> "You learned 1 word. It will come back in a few days so you don’t forget it."
            else -> "You learned $total words and phrases. They will come back in a few days so you don’t forget them."
        }
        content.add(label(text, 17f, light).apply { gravity = Gravity.CENTER }, 12)
        buttons.add(button("Done", yellow, dark) { finish() }, 0)
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun LinearLayout.add(v: View, topMargin: Int) = addView(
        v,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { this.topMargin = dp(topMargin) },
    )

    private fun label(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
    }

    private fun button(s: String, back: Int, front: Int, onClick: () -> Unit) = label(s, 18f, front).apply {
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(60)
        background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(back)
        }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
