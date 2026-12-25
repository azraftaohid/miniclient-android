package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import me.azraftaohid.miniclient.ui.viewer.findMatches

/** What the find bar looks for. */
internal data class FindQuery(val text: String = "", val matchCase: Boolean = false) {
    /** Where the matches in [content] start, in order. They do not overlap. */
    fun matchesIn(content: String, checkActive: () -> Unit = {}): IntArray =
        findMatches(content, text, ignoreCase = !matchCase, checkActive)
}

/**
 * The find and replace bar.
 *
 * @property matches where the query is in the text, or null while it is being searched
 * @property current the index of the match that is selected, or -1 if none is
 * @property report what the last replacement has done, or null
 */
internal class EditorFind(
    val query: FindQuery = FindQuery(),
    val replacement: String = "",
    val matches: IntArray? = IntArray(0),
    val current: Int = -1,
    val report: String? = null,
) {
    fun copy(
        query: FindQuery = this.query,
        replacement: String = this.replacement,
        matches: IntArray? = this.matches,
        current: Int = this.current,
        report: String? = this.report,
    ) = EditorFind(query, replacement, matches, current, report)

    /** Empty while there is nothing to search for, or the search is still running. */
    val countText: String
        get() = when {
            query.text.isEmpty() || matches == null -> ""
            matches.isEmpty() -> "0 matches"
            current >= 0 -> "${current + 1} / ${matches.size}"
            matches.size == 1 -> "1 match"
            else -> "${matches.size} matches"
        }
}

internal fun replacedReport(count: Int): String = when (count) {
    0 -> "No matches found"
    1 -> "Replaced 1 occurrence"
    else -> "Replaced $count occurrences"
}

/** The index of the match that is exactly the selection, or -1. */
internal fun selectedMatch(matches: IntArray, length: Int, selection: TextRange): Int =
    if (selection.length != length) -1 else matches.binarySearch(selection.min).coerceAtLeast(-1)

/** Selects the first match that begins at [offset] or later. After the last match comes the first one. */
private fun TextFieldState.selectFrom(offset: Int, query: FindQuery): Boolean {
    val matches = query.matchesIn(text.toString())
    if (matches.isEmpty()) return false
    val index = matches.binarySearch(offset).let { if (it < 0) it.inv() else it }
    select(matches[index % matches.size], query)
    return true
}

private fun TextFieldState.select(match: Int, query: FindQuery) =
    edit { selection = TextRange(match, match + query.text.length) }

/** Selects the match at the cursor or after it. Returns false if there is none. */
internal fun TextFieldState.selectNearest(query: FindQuery): Boolean = selectFrom(selection.min, query)

/** Selects the next match. Returns false if there is none. */
internal fun TextFieldState.selectNext(query: FindQuery): Boolean = selectFrom(selection.max, query)

/** Selects the match before the selection. Before the first match comes the last one. */
internal fun TextFieldState.selectPrevious(query: FindQuery): Boolean {
    val matches = query.matchesIn(text.toString())
    if (matches.isEmpty()) return false
    val index = matches.binarySearch(selection.min).let { if (it < 0) it.inv() else it } - 1
    select(matches[index.mod(matches.size)], query)
    return true
}

/**
 * Replaces the selected match, or the next one if none is selected, and selects the one after it.
 *
 * @return how many were replaced, which is 0 or 1
 */
internal fun TextFieldState.replaceCurrent(query: FindQuery, replacement: String): Int {
    val matches = query.matchesIn(text.toString())
    if (matches.isEmpty()) return 0
    val index = matches.binarySearch(selection.min).let { if (it < 0) it.inv() else it }
    val match = matches[index % matches.size]
    val end = match + replacement.length
    edit {
        replace(match, match + query.text.length, replacement)
        selection = TextRange(end)
    }
    selectFrom(end, query)
    return 1
}

/** Replaces every match in one edit, so that one undo brings them all back. Returns how many there were. */
internal fun TextFieldState.replaceAll(query: FindQuery, replacement: String): Int {
    val old = text.toString()
    val matches = query.matchesIn(old)
    if (matches.isEmpty()) return 0
    val length = query.text.length
    // One change for all of them. Thousands of single ones would each move the rest of the text.
    val start = matches.first()
    val end = matches.last() + length
    val new = buildString {
        var copied = start
        for (match in matches) {
            append(old, copied, match).append(replacement)
            copied = match + length
        }
    }
    val before = matches.count { it < selection.min }
    val cursor = selection.min + before * (replacement.length - length)
    edit {
        replace(start, end, new)
        selection = TextRange(cursor.coerceIn(0, this.length))
    }
    return matches.size
}
