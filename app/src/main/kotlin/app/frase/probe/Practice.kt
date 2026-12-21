package app.frase.probe

import android.content.Context
import org.json.JSONObject

/** Chooses what to practice, and remembers when each word should come back. */
object Practice {
    class Card(val text: String, val meaning: String, val phrase: Phrase?, val example: Example?)

    private const val SESSION = 10
    private const val DAY = 24 * 60 * 60 * 1000L

    /** Days until a word returns after knowing it once, twice, … */
    private val WAIT = longArrayOf(1, 3, 7, 14, 30, 90)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("practice", Context.MODE_PRIVATE)
    private fun key(text: String) = "w_$text"

    /** Saved words first, then new words and phrases from the latest videos. Only those that are due. */
    fun ready(ctx: Context, data: Language.Data): List<Card> {
        val cards = LinkedHashMap<String, Card>()
        StudyList.all(ctx).forEach { item ->
            val phrase = item.phrase?.let { data.dictionary.phrase(it) }
            val example = if (item.phrase != null) phrase?.example else data.dictionary.word(item.text).firstOrNull()?.example
            cards[item.text] = Card(item.text, item.meaning, phrase, example)
        }
        val level = Prefs.level(ctx)
        if (level > 0) Transcript.lines(ctx).asReversed().forEach { line ->
            data.highlighter.find(line, level).forEach { m ->
                if (m.phrase != null) {
                    val p = data.dictionary.phrase(m.phrase)
                    if (p != null) cards.getOrPut(p.name) { Card(p.name, p.meaning, p, p.example) }
                } else {
                    val r = data.dictionary.word(line.substring(m.start, m.end)).firstOrNull()
                    if (r != null) cards.getOrPut(r.base) { Card(r.base, r.meaning, null, r.example) }
                }
            }
        }
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        return cards.values.filter { due(p.getString(key(it.text), null)) <= now }
    }

    fun session(ctx: Context, data: Language.Data) = ready(ctx, data).take(SESSION)

    fun known(ctx: Context, card: Card) {
        val times = JSONObject(prefs(ctx).getString(key(card.text), null) ?: "{}").optInt("times")
        val next = System.currentTimeMillis() + WAIT[times.coerceAtMost(WAIT.size - 1)] * DAY
        save(ctx, card, times + 1, next)
    }

    fun notYet(ctx: Context, card: Card) = save(ctx, card, 0, 0)

    private fun due(saved: String?) = if (saved == null) 0 else JSONObject(saved).optLong("due")

    private fun save(ctx: Context, card: Card, times: Int, due: Long) =
        prefs(ctx).edit().putString(key(card.text), JSONObject().put("times", times).put("due", due).toString()).apply()
}
