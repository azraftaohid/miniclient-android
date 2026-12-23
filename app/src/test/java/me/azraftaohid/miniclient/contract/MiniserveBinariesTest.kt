package me.azraftaohid.miniclient.contract

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A missing binary must fail the contract tests. It must never skip them. */
class MiniserveBinariesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fork: File by lazy { executable("fork") }
    private val upstream: File by lazy { executable("upstream") }

    @Test
    fun `returns the fork and then upstream`() {
        assertEquals(listOf(fork, upstream), miniserveBinaries("$fork:$upstream"))
    }

    @Test
    fun `fails when the variable is not set`() {
        assertFails(null, "is not set")
        assertFails("", "is not set")
    }

    @Test
    fun `fails unless there are two binaries`() {
        assertFails("$fork", "exactly two")
        assertFails("$fork:$upstream:$fork", "exactly two")
    }

    @Test
    fun `fails when a binary does not exist`() {
        assertFails("$fork:${folder.root}/missing", "does not exist")
        assertFails("$fork:", "does not exist")
    }

    @Test
    fun `fails when a binary is not executable`() {
        assertFails("$fork:${folder.newFile("plain")}", "not executable")
    }

    private fun executable(name: String) = folder.newFile(name).apply { setExecutable(true) }

    private fun assertFails(value: String?, message: String) {
        val error = assertThrows(AssertionError::class.java) { miniserveBinaries(value) }
        assertTrue(error.message, error.message.orEmpty().contains(message))
    }
}
