package app.hub.text

/**
 * The shared Rust core's answers (shared/core): a record a line, fields split by tabs, the first
 * saying what the record is. Tabs, line breaks and backslashes inside a field come escaped.
 */
object CoreRecords {
    /** Every record in [text], each as its fields (the kind first). */
    fun all(text: String): List<List<String>> = text.lineSequence().filter { it.isNotEmpty() }.map(::fields).toList()

    /** One line's fields, unescaped. */
    fun fields(line: String): List<String> {
        if ('\\' !in line) return line.split('\t')
        val out = mutableListOf<String>()
        val field = StringBuilder()
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\t' -> {
                    out += field.toString()
                    field.clear()
                }
                c == '\\' && i + 1 < line.length -> {
                    i++
                    field.append(
                        when (line[i]) {
                            't' -> '\t'
                            'n' -> '\n'
                            'r' -> '\r'
                            else -> line[i]
                        },
                    )
                }
                else -> field.append(c)
            }
            i++
        }
        out += field.toString()
        return out
    }
}
