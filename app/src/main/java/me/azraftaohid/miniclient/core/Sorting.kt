package me.azraftaohid.miniclient.core

import kotlinx.serialization.Serializable

enum class SortField { NAME, SIZE, DATE }

/** The order the user sees: `ASC` is A to Z, smallest first or oldest first. */
enum class SortDirection { ASC, DESC }

/**
 * How a folder is sorted.
 *
 * @property foldersFirst applied by the app after loading, because miniserve has no parameter for it
 */
@Serializable
data class Sorting(
    val field: SortField = SortField.NAME,
    val direction: SortDirection = SortDirection.ASC,
    val foldersFirst: Boolean = true,
) {
    /**
     * The query parameters that make miniserve return this order (`B-1`). miniserve sorts names from
     * A to Z but sizes and dates from high to low, and `order=asc` reverses that. For names, `asc` and
     * `desc` therefore mean the opposite of what the user sees.
     */
    fun toQueryParameters(): Map<String, String> {
        val isReversed = (field == SortField.NAME) == (direction == SortDirection.DESC)
        val sort = when (field) {
            SortField.NAME -> "name"
            SortField.SIZE -> "size"
            SortField.DATE -> "date"
        }
        return mapOf("sort" to sort, "order" to if (isReversed) "asc" else "desc")
    }
}
