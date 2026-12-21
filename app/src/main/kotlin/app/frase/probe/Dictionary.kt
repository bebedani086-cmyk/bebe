package app.frase.probe

/** A tab-separated file sorted by its first column, searched in place so it needs no big map in memory. */
class SortedTable(private val data: ByteArray) {

    /** The columns after the key, or null. */
    fun find(key: String): List<String>? {
        val wanted = key.toByteArray()
        var low = 0
        var high = data.size
        while (low < high) {
            var line = (low + high) ushr 1
            while (line > low && data[line - 1] != NEWLINE) line--
            var end = line
            while (end < data.size && data[end] != NEWLINE) end++
            val order = compare(line, wanted)
            when {
                order == 0 -> return String(data, line, end - line, Charsets.UTF_8).split('\t').drop(1)
                order < 0 -> low = end + 1
                else -> high = line
            }
        }
        return null
    }

    private fun compare(line: Int, key: ByteArray): Int {
        for (i in key.indices) {
            val b = data.getOrElse(line + i) { NEWLINE }
            if (b == TAB || b == NEWLINE) return -1
            if (b != key[i]) return (b.toInt() and 0xff) - (key[i].toInt() and 0xff)
        }
        return if (data.getOrElse(line + key.size) { TAB } == TAB) 0 else 1
    }

    private companion object {
        const val TAB = '\t'.code.toByte()
        const val NEWLINE = '\n'.code.toByte()
    }
}

class Example(val spanish: String, val english: String)

/** One meaning of a word: "di" can come from "dar" or from "decir". */
class Reading(val base: String, val kind: String, val meaning: String, val example: Example?)

class Phrase(val name: String, val verbChanges: Boolean, val meaning: String, val note: String, val example: Example?)

/** Meanings and examples, all on the phone. */
class Dictionary(
    private val phrases: SortedTable,
    private val forms: SortedTable,
    private val entries: SortedTable,
    private val examples: SortedTable,
) {
    fun phrase(id: String): Phrase? = phrases.find(id)?.let {
        Phrase(it[0], it[1] == "V", it[2], it[3], if (it[4].isEmpty()) null else Example(it[4], it[5]))
    }

    fun word(word: String): List<Reading> {
        val form = guesses(word.lowercase()).firstNotNullOfOrNull { forms.find(it) } ?: return emptyList()
        return form[0].split('|').mapNotNull { ref ->
            val e = entries.find(ref.substringBefore('@')) ?: return@mapNotNull null
            val x = if ('@' in ref) examples.find(ref.substringAfter('@')) else null
            Reading(e[0], e[1], e[2], x?.let { Example(it[0], it[1]) })
        }
    }

    /** The word itself, then without pronouns stuck to its end ("contárselo" → "contar"), then without a plural s. */
    private fun guesses(word: String): Sequence<String> = sequence {
        yield(word)
        var rest = word
        repeat(2) {
            rest = PRONOUNS.firstOrNull { rest.length > it.length + 2 && rest.endsWith(it) }?.let { rest.removeSuffix(it) } ?: return@repeat
            yield(rest)
            yield(rest.map { ACCENTS[it] ?: it }.joinToString(""))
        }
        if (word.endsWith("es")) yield(word.dropLast(2))
        if (word.endsWith("s")) yield(word.dropLast(1))
    }

    private companion object {
        val PRONOUNS = listOf("nos", "los", "las", "les", "me", "te", "se", "lo", "la", "le")
        val ACCENTS = mapOf('á' to 'a', 'é' to 'e', 'í' to 'i', 'ó' to 'o', 'ú' to 'u')
    }
}
