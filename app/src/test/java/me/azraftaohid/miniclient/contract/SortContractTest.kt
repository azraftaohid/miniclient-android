package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The order shown matches the label for every sort option (`B-1`, `INV-28`). */
@RunWith(Parameterized::class)
class SortContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `every order is the one its label promises`() {
        // Each field gives a different order. Names are compared as numbers where they contain some.
        file("A.txt", size = 20, modified = 3)
        file("b2.txt", size = 30, modified = 1)
        file("b10.txt", size = 10, modified = 2)
        val ascending = mapOf(
            SortField.NAME to listOf("A.txt", "b2.txt", "b10.txt"),
            SortField.SIZE to listOf("b10.txt", "A.txt", "b2.txt"),
            SortField.DATE to listOf("b2.txt", "b10.txt", "A.txt"),
        )

        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking {
                val connection = server.connect()
                for ((field, names) in ascending) {
                    for (direction in SortDirection.entries) {
                        val listing = connection.list(RemotePath.ROOT, Sorting(field, direction))
                        val expected = if (direction == SortDirection.ASC) names else names.reversed()
                        assertEquals("$field $direction", expected, listing.entries.map { it.name })
                    }
                }
            }
        }
    }

    private fun file(name: String, size: Int, modified: Long) {
        val file = folder.root.write(name, "x".repeat(size))
        assertTrue(file.setLastModified(1_700_000_000_000 + modified * 60_000))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
