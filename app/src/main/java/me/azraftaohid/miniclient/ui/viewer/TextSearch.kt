package me.azraftaohid.miniclient.ui.viewer

/**
 * Finds every place where [query] is in [text]. Matches do not overlap.
 *
 * @param checkActive called now and then. It throws if nobody waits for the result any more.
 * @return where the matches start, in order
 */
internal fun findMatches(
    text: String,
    query: String,
    ignoreCase: Boolean = true,
    checkActive: () -> Unit = {},
): IntArray {
    if (query.isEmpty()) return IntArray(0)
    var matches = IntArray(64)
    var count = 0
    var index = 0
    var nextCheck = 0
    while (index <= text.length - query.length) {
        if (index >= nextCheck) {
            checkActive()
            nextCheck = index + CHECK_INTERVAL
        }
        // Looking at one character first makes this several times faster.
        if (text[index].equals(query[0], ignoreCase) &&
            text.regionMatches(index, query, 0, query.length, ignoreCase)
        ) {
            if (count == matches.size) matches = matches.copyOf(count * 2)
            matches[count++] = index
            index += query.length
        } else {
            index++
        }
    }
    return matches.copyOf(count)
}

private const val CHECK_INTERVAL = 100_000
