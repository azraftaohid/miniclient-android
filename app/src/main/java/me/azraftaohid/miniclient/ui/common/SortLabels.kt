package me.azraftaohid.miniclient.ui.common

import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.storage.BrowseDensity

internal val SortField.label: String
    get() = when (this) {
        SortField.NAME -> "Name"
        SortField.SIZE -> "Size"
        SortField.DATE -> "Modified"
    }

/** What this direction means for the user, such as "Newest first". */
internal fun SortDirection.labelFor(field: SortField): String {
    val isAscending = this == SortDirection.ASC
    return when (field) {
        SortField.NAME -> if (isAscending) "A to Z" else "Z to A"
        SortField.SIZE -> if (isAscending) "Smallest first" else "Largest first"
        SortField.DATE -> if (isAscending) "Oldest first" else "Newest first"
    }
}

internal val BrowseDensity.label: String
    get() = when (this) {
        BrowseDensity.COMPACT -> "Compact"
        BrowseDensity.DEFAULT -> "Default"
        BrowseDensity.COMFORTABLE -> "Comfortable"
    }
