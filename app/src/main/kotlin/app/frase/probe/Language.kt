package app.frase.probe

import android.content.Context
import android.graphics.Color
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan

/** The Spanish level data, and how highlights look. */
object Language {
    val CHUNK = Color.rgb(255, 214, 90)
    val NEW_WORD = Color.rgb(120, 215, 255)

    @Volatile var loaded: Highlighter? = null
        private set

    /** Reads the data the first time (a moment's work: not on the main thread). */
    @Synchronized
    fun highlighter(ctx: Context): Highlighter = loaded ?: Highlighter(read(ctx, "words"), read(ctx, "chunks")).also { loaded = it }

    private fun read(ctx: Context, name: String) =
        ctx.assets.open("lang/$name.tsv").bufferedReader().useLines { Highlighter.parse(it) }

    fun style(text: String, highlighter: Highlighter?, level: Int): CharSequence {
        val s = SpannableString(text)
        if (highlighter == null || level == 0) return s
        for (m in highlighter.find(text, level)) {
            s.setSpan(ForegroundColorSpan(if (m.isChunk) CHUNK else NEW_WORD), m.start, m.end, 0)
            if (m.isChunk) s.setSpan(UnderlineSpan(), m.start, m.end, 0)
        }
        return s
    }
}
