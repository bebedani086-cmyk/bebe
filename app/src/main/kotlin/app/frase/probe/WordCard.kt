package app.frase.probe

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The card that explains a tapped word or phrase. Used over videos and on the main screen. */
class WordCard(private val ctx: Context, private val data: Language.Data, private val onClose: () -> Unit, private val onChange: () -> Unit) {

    private val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(10), dp(18), dp(16))
    }
    val view: View = ScrollView(ctx).apply {
        background = box(Color.rgb(24, 27, 36), 18)
        addView(body)
    }

    /** Explains what is at this position; false if there is no word there. */
    fun showAt(text: String, position: Int): Boolean {
        val word = data.highlighter.wordAt(text, position) ?: return false
        val phrase = data.highlighter.phrases(text).firstOrNull { position in it.start until it.end }
        if (phrase?.phrase != null) showPhrase(phrase.phrase, text.substring(phrase.start, phrase.end).replace('\n', ' '))
        else showWord(text.substring(word.start, word.end))
        return true
    }

    fun showPhrase(id: String, heard: String?) {
        val p = data.dictionary.phrase(id) ?: return
        body.removeAllViews()
        val color = Language.phraseColor(p)
        header(p.name, color, StudyList.Item(p.name, p.meaning, id))
        add(if (p.verbChanges) "Phrase · the verb changes" else "Phrase · always the same", 13f, SOFT, 0)
        if (heard != null && !heard.equals(p.name.trim('¿', '?', '¡', '!'), ignoreCase = true)) add("You heard: $heard", 15f, color, 8)
        add(p.meaning, 19f, Color.WHITE, 8)
        add(p.note, 15f, LIGHT, 6)
        example(p.example)
        val words = Regex("\\p{L}+").findAll(heard ?: p.name).map { it.value }.toList()
        add("Word by word", 13f, SOFT, 14)
        var row = LinearLayout(ctx)
        words.forEachIndexed { i, w ->
            if (i % 4 == 0) row = LinearLayout(ctx).also { body.addView(it, params(6)) }
            row.addView(
                button(w) { showWord(w, id, heard) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(6) },
            )
        }
        onChange()
    }

    fun showWord(word: String, fromPhrase: String? = null, heard: String? = null) {
        body.removeAllViews()
        val readings = data.dictionary.word(word)
        val shown = word.lowercase()
        header(shown, Language.NEW_WORD, readings.firstOrNull()?.let { StudyList.Item(shown, it.meaning, null) })
        if (readings.isEmpty()) {
            add("No translation found. It may be a name, or a word the app misheard.", 16f, LIGHT, 8)
        }
        readings.forEachIndexed { i, r ->
            val from = if (r.base == shown) "" else " · from ${r.base}"
            val level = data.highlighter.wordLevel(word)?.takeIf { i == 0 }?.let { " · about ${Language.LEVELS[it - 1]}" } ?: ""
            add(r.kind + from + level, 13f, SOFT, if (i == 0) 0 else 16)
            add(r.meaning, if (i == 0) 19f else 17f, Color.WHITE, 4)
            example(r.example)
        }
        if (fromPhrase != null) body.addView(button("← Back to the phrase") { showPhrase(fromPhrase, heard) }, params(16, wrap = true))
        onChange()
    }

    private fun header(title: String, color: Int, item: StudyList.Item?) {
        val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(
            label(title, 23f, color).apply { typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (item != null) {
            lateinit var save: TextView
            fun name() = if (StudyList.has(ctx, item.text)) "★ Saved" else "☆ Save"
            save = button(name()) {
                StudyList.toggle(ctx, item)
                save.text = name()
            }
            row.addView(save, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)))
        }
        row.addView(
            label("✕", 18f, LIGHT).apply {
                gravity = Gravity.CENTER
                contentDescription = "Close"
                setOnClickListener { onClose() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = -dp(12) },
        )
        body.addView(row)
    }

    private fun example(e: Example?) {
        if (e == null) return
        val text = SpannableStringBuilder(e.spanish)
        text.setSpan(ForegroundColorSpan(Color.WHITE), 0, text.length, 0)
        text.append("\n").append(e.english)
        text.setSpan(StyleSpan(Typeface.ITALIC), e.spanish.length, text.length, 0)
        body.addView(
            label("", 16f, SOFT).apply {
                this.text = text
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = box(Color.rgb(38, 42, 54), 10)
            },
            params(10),
        )
    }

    private fun add(s: String, size: Float, color: Int, top: Int) = body.addView(label(s, size, color), params(top))

    private fun params(top: Int, wrap: Boolean = false) = LinearLayout.LayoutParams(
        if (wrap) LinearLayout.LayoutParams.WRAP_CONTENT else LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private fun label(s: String, size: Float, color: Int) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
    }

    private fun button(s: String, onClick: () -> Unit) = label(s, 15f, Color.WHITE).apply {
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(13), 0, dp(13), 0)
        background = box(Color.rgb(52, 56, 70), 20)
        setOnClickListener { onClick() }
    }

    private fun box(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private companion object {
        val SOFT = Color.rgb(160, 165, 178)
        val LIGHT = Color.rgb(215, 218, 226)
    }
}
