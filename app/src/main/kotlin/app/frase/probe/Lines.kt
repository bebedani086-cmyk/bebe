package app.frase.probe

/** Splits a sentence into caption lines. Lines already full never change as more words arrive. */
object Lines {
    fun wrap(text: String, fits: (String) -> Boolean): List<IntRange> {
        val lines = mutableListOf<IntRange>()
        var start = -1
        var end = -1
        for (m in Regex("\\S+").findAll(text)) {
            when {
                start < 0 -> start = m.range.first
                !fits(text.substring(start, m.range.last + 1)) -> {
                    lines += start..end
                    start = m.range.first
                }
            }
            end = m.range.last
        }
        if (start >= 0) lines += start..end
        return lines
    }
}
