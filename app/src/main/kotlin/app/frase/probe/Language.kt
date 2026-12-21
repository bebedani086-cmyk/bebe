package app.frase.probe

import android.content.Context
import android.graphics.Color
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan

/** The Spanish data, and how highlights look. */
object Language {
    /** Phrases that never change: "sin embargo". */
    val FIXED = Color.rgb(255, 214, 90)

    /** Phrases whose verb changes: "tengo que", "tuvimos que". */
    val CHANGING = Color.rgb(150, 230, 140)
    val NEW_WORD = Color.rgb(120, 200, 255)

    val LEVELS = listOf("A1", "A2", "B1", "B2", "C1", "C2")

    class Data(val highlighter: Highlighter, val dictionary: Dictionary)

    @Volatile var loaded: Data? = null
        private set

    /** Reads the data the first time (a moment's work: not on the main thread). */
    @Synchronized
    fun load(ctx: Context): Data = loaded ?: Data(
        Highlighter(
            ctx.assets.open("lang/words.tsv").bufferedReader().useLines { Highlighter.parseWords(it) },
            ctx.assets.open("lang/chunks.tsv").bufferedReader().useLines { Highlighter.parseChunks(it) },
        ),
        Dictionary(table(ctx, "phrases"), table(ctx, "forms"), table(ctx, "dict"), table(ctx, "examples")),
    ).also { loaded = it }

    private fun table(ctx: Context, name: String) = SortedTable(ctx.assets.open("lang/$name.tsv").use { it.readBytes() })

    fun phraseColor(phrase: Phrase?) = if (phrase?.verbChanges == true) CHANGING else FIXED

    fun style(text: String, level: Int): CharSequence {
        val s = SpannableString(text)
        val data = loaded ?: return s
        if (level == 0) return s
        for (m in data.highlighter.find(text, level)) {
            val color = if (m.phrase == null) NEW_WORD else phraseColor(data.dictionary.phrase(m.phrase))
            s.setSpan(ForegroundColorSpan(color), m.start, m.end, 0)
            if (m.phrase != null) s.setSpan(UnderlineSpan(), m.start, m.end, 0)
        }
        return s
    }
}
