package app.frase.probe

/** Splits a sentence into caption lines. */
object Lines {
    /** [together] are the phrases that should not be split over two lines, if they fit on one. */
    fun wrap(text: String, together: List<IntRange> = emptyList(), fits: (String) -> Boolean): List<IntRange> {
        val lines = mutableListOf<IntRange>()
        var start = -1
        var end = -1
        fun add(part: IntRange) {
            if (start >= 0 && !fits(text.substring(start, part.last + 1))) {
                lines += start..end
                start = -1
            }
            if (start < 0) start = part.first
            end = part.last
        }
        val words = Regex("\\S+").findAll(text).map { it.range }.toList()
        var i = 0
        while (i < words.size) {
            val phrase = together.firstOrNull { words[i].first <= it.first && it.first <= words[i].last }
            var j = i
            if (phrase != null) while (j + 1 < words.size && words[j + 1].first <= phrase.last) j++
            val whole = words[i].first..words[j].last
            if (fits(text.substring(whole.first, whole.last + 1))) add(whole) else for (k in i..j) add(words[k])
            i = j + 1
        }
        if (start >= 0) lines += start..end
        return lines
    }
}
