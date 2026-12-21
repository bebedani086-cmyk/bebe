package app.frase.probe

/** Finds phrases ("chunks") and likely new words for a learner's level. Levels: 1 = A1 … 6 = C2. */
class Highlighter(private val words: Map<String, Int>, private val chunks: Map<String, Chunk>) {

    /** [id] is the phrase's number in phrases.tsv. [beforeVerb]: only a phrase if an infinitive follows. */
    class Chunk(val level: Int, val id: String, val beforeVerb: Boolean)

    /** [phrase] is null for a single new word. */
    data class Mark(val start: Int, val end: Int, val phrase: String?)

    private data class Token(val start: Int, val end: Int, val text: String, val name: Boolean)

    private val longest = chunks.keys.maxOfOrNull { k -> k.count { it == ' ' } + 1 } ?: 0

    fun wordLevel(word: String): Int? = words[word.lowercase()]

    /** What to color for this level. Everything else stays white. */
    fun find(text: String, level: Int): List<Mark> {
        val marks = mutableListOf<Mark>()
        scan(text, level + 2) { start, end, chunk, word ->
            // A phrase below this level is already known: skip it whole, without marking its words.
            if (chunk != null) {
                if (chunk.level >= level) marks += Mark(start, end, chunk.id)
            } else if (word != null && !word.name && (words[word.text] ?: 0) in level + 1..level + 2) {
                // New words: the next two levels up. Much rarer ones are usually names or mishearings.
                marks += Mark(start, end, null)
            }
        }
        return marks
    }

    /** Every phrase of any level: these stay together on a line and open together when tapped. */
    fun phrases(text: String): List<Mark> {
        val marks = mutableListOf<Mark>()
        scan(text, 9) { start, end, chunk, _ -> if (chunk != null) marks += Mark(start, end, chunk.id) }
        return marks
    }

    /** The word at this position, or null between words. */
    fun wordAt(text: String, position: Int): Mark? =
        WORD.findAll(text).firstOrNull { position in it.range }?.let { Mark(it.range.first, it.range.last + 1, null) }

    private fun scan(text: String, maxLevel: Int, found: (Int, Int, Chunk?, Token?) -> Unit) {
        val tokens = tokens(text)
        var i = 0
        while (i < tokens.size) {
            val (size, chunk) = chunkAt(text, tokens, i, maxLevel)
            if (chunk != null) {
                found(tokens[i].start, tokens[i + size - 1].end, chunk, null)
                i += size
            } else {
                found(tokens[i].start, tokens[i].end, null, tokens[i])
                i++
            }
        }
    }

    /** The longest phrase starting at word [i], with its number of words. */
    private fun chunkAt(text: String, tokens: List<Token>, i: Int, maxLevel: Int): Pair<Int, Chunk?> {
        var size = 0
        var best: Chunk? = null
        val key = StringBuilder(tokens[i].text)
        for (n in 2..longest) {
            val next = tokens.getOrNull(i + n - 1) ?: break
            if (!together(text, tokens[i + n - 2], next)) break
            key.append(' ').append(next.text)
            val chunk = chunks[key.toString()] ?: continue
            if (chunk.level > maxLevel) continue
            if (chunk.beforeVerb) {
                val verb = tokens.getOrNull(i + n) ?: continue
                if (!together(text, next, verb) || !isInfinitive(verb.text)) continue
            }
            size = n
            best = chunk
        }
        return size to best
    }

    /** A comma or full stop between two words means they are not one phrase. */
    private fun together(text: String, a: Token, b: Token) = text.substring(a.end, b.start).isBlank()

    private fun isInfinitive(word: String) = INFINITIVE.matches(word) && word !in NOT_VERBS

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
        private val INFINITIVE = Regex("\\p{L}*[aeiáéí]r(me|te|se|lo|la|le|nos|los|las|les){0,2}")
        private val NOT_VERBS = setOf("ayer", "mujer", "lugar", "bar", "mar", "par", "azúcar", "taller", "alquiler", "hogar", "militar", "popular", "cualquier")

        fun parseWords(lines: Sequence<String>): Map<String, Int> =
            lines.map { it.split('\t') }.associateTo(HashMap()) { it[0] to it[1].toInt() }

        fun parseChunks(lines: Sequence<String>): Map<String, Chunk> =
            lines.map { it.split('\t') }.associateTo(HashMap()) { it[0] to Chunk(it[1].toInt(), it[2].padStart(4, '0'), it[3] == "i") }
    }
}
