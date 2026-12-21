package app.frase.probe

/** Finds phrases ("chunks") and likely new words for a learner's level. Levels: 1 = A1 … 6 = C2. */
class Highlighter(private val words: Map<String, Int>, private val chunks: Map<String, Int>) {

    data class Mark(val start: Int, val end: Int, val isChunk: Boolean)

    private data class Token(val start: Int, val end: Int, val text: String, val name: Boolean)

    private val longest = chunks.keys.maxOfOrNull { k -> k.count { it == ' ' } + 1 } ?: 0

    fun find(text: String, level: Int): List<Mark> {
        val tokens = tokens(text)
        val marks = mutableListOf<Mark>()
        var i = 0
        while (i < tokens.size) {
            val size = chunkAt(text, tokens, i, level)
            val t = tokens[i]
            if (size > 0) {
                // A phrase below this level is already known: skip it whole, without marking its words.
                if (known(tokens, i, size) >= level) marks += Mark(t.start, tokens[i + size - 1].end, true)
                i += size
                continue
            }
            // New words: the next two levels up. Much rarer ones are usually names or mishearings.
            if (!t.name && (words[t.text] ?: 0) in level + 1..level + 2) marks += Mark(t.start, t.end, false)
            i++
        }
        return marks
    }

    private fun known(tokens: List<Token>, i: Int, size: Int) =
        chunks[tokens.subList(i, i + size).joinToString(" ") { it.text }] ?: 0

    /** How many words the longest suitable phrase starting at [i] has, or 0. */
    private fun chunkAt(text: String, tokens: List<Token>, i: Int, level: Int): Int {
        var found = 0
        val key = StringBuilder(tokens[i].text)
        for (n in 2..longest) {
            val next = tokens.getOrNull(i + n - 1) ?: break
            // A comma or full stop between two words means they are not one phrase.
            if (text.substring(tokens[i + n - 2].end, next.start).isNotBlank()) break
            key.append(' ').append(next.text)
            if ((chunks[key.toString()] ?: 99) <= level + 2) found = n
        }
        return found
    }

    private fun tokens(text: String): List<Token> {
        var sentenceStart = true
        var from = 0
        return WORD.findAll(text).map { m ->
            if (text.substring(from, m.range.first).any { it in ".?!¿¡…" }) sentenceStart = true
            from = m.range.last + 1
            val name = !sentenceStart && m.value[0].isUpperCase()
            sentenceStart = false
            Token(m.range.first, from, m.value.lowercase(), name)
        }.toList()
    }

    companion object {
        private val WORD = Regex("\\p{L}+")

        fun parse(lines: Sequence<String>): Map<String, Int> = lines.mapNotNull {
            val tab = it.indexOf('\t')
            if (tab < 0) null else it.substring(0, tab) to it.substring(tab + 1).trim().toInt()
        }.toMap(HashMap())
    }
}
