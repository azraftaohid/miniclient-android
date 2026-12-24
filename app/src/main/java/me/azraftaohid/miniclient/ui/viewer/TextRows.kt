package me.azraftaohid.miniclient.ui.viewer

/**
 * Where the rows of the text view start in [text]. A row is a line, or a part of one that is too long to be drawn
 * at once, such as in a minified script.
 */
internal class TextRows(val text: String) {
    private val starts: IntArray
    private val lines: IntArray

    init {
        var count = 0
        forEachRow { _, _ -> count++ }
        starts = IntArray(count)
        lines = IntArray(count)
        var row = 0
        forEachRow { start, line ->
            starts[row] = start
            lines[row++] = line
        }
    }

    val size: Int get() = starts.size

    /** At least 1, because an empty text has one empty line. */
    val lineCount: Int get() = lines.last()

    /** How wide the widest row is, in the unit of [columnsBetween]. */
    val maxColumns: Int = (0 until size).maxOf { columnsBetween(start(it), end(it)) }

    fun start(row: Int): Int = starts[row]

    /** The end of the row, without its line break. */
    fun end(row: Int): Int {
        var end = if (row + 1 < size) starts[row + 1] else text.length
        if (end > starts[row] && text[end - 1] == '\n') end--
        if (end > starts[row] && text[end - 1] == '\r') end--
        return end
    }

    /** The number of the line that starts in this row, counting from 1. Null if the row continues a line. */
    fun lineNumber(row: Int): Int? = lines[row].takeIf { row == 0 || lines[row - 1] != it }

    /** The row that contains the character at [offset]. */
    fun rowAt(offset: Int): Int {
        val found = starts.binarySearch(offset)
        return if (found >= 0) found else -found - 2
    }

    /** About how many digits would be as wide as this part of a row. */
    fun columnsBetween(start: Int, end: Int): Int {
        var columns = 0
        for (index in start until end) {
            val char = text[index]
            // From here on, there are mostly scripts whose characters are twice as wide.
            columns += if (char == '\t' || char >= 'ᄀ') 2 else 1
        }
        return columns
    }

    private inline fun forEachRow(action: (start: Int, line: Int) -> Unit) {
        var start = 0
        var line = 1
        var index = 0
        action(start, line)
        while (index < text.length) {
            val char = text[index++]
            val next = if (index < text.length) text[index] else null
            val isLineEnd = char == '\n' || char == '\r'
            if (char == '\r' && next == '\n') index++
            if (isLineEnd) line++
            // Neither a line break nor half of an emoji may start a row.
            val isTooLong = index - start >= MAX_ROW_LENGTH && next != null && next != '\n' && next != '\r' &&
                !next.isLowSurrogate()
            if (isLineEnd || isTooLong) {
                start = index
                action(start, line)
            }
        }
    }

    companion object {
        /** Compose cannot lay out a row that is wider than about 260,000 pixels. */
        const val MAX_ROW_LENGTH = 1_000
    }
}
