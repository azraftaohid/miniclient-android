package me.azraftaohid.miniclient.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SortingTest {

    @Test
    fun `the order is reversed for names only`() {
        val expected = mapOf(
            Sorting(SortField.NAME, SortDirection.ASC) to "sort=name&order=desc",
            Sorting(SortField.NAME, SortDirection.DESC) to "sort=name&order=asc",
            Sorting(SortField.SIZE, SortDirection.ASC) to "sort=size&order=asc",
            Sorting(SortField.SIZE, SortDirection.DESC) to "sort=size&order=desc",
            Sorting(SortField.DATE, SortDirection.ASC) to "sort=date&order=asc",
            Sorting(SortField.DATE, SortDirection.DESC) to "sort=date&order=desc",
        )
        assertEquals(expected, expected.keys.associateWith(::query))
    }

    @Test
    fun `folders first does not change the query`() {
        assertEquals(query(Sorting(foldersFirst = true)), query(Sorting(foldersFirst = false)))
    }

    private fun query(sorting: Sorting) =
        sorting.toQueryParameters().entries.joinToString("&") { (name, value) -> "$name=$value" }
}
