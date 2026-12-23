package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.serverErrorOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Passwords are sent as UTF-8, and a refusal says what is missing (`B-20`, `PROT-09`). */
@RunWith(Parameterized::class)
class AuthContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `passwords with any characters work, and others are refused`() {
        folder.root.write("a.txt")

        MiniserveProcess.start(version, folder.root, "-a", "jösé:pä ss 日本€").use { server ->
            runBlocking {
                val connection = server.connect(user = "jösé", password = "pä ss 日本€")
                assertEquals(listOf("a.txt"), connection.listing.entries.map { it.name })
                assertEquals("hello\n", connection.api.readFile(pathOf("a.txt"), 100).bytes.decodeToString())
            }
            assertEquals(ServerError.PasswordRequired, serverErrorOf { server.api().openAddress() })
            assertEquals(ServerError.PasswordRequired, serverErrorOf { server.api().fileInfo(pathOf("a.txt")) })
            for ((user, password) in listOf("jösé" to "wrong", "jösé" to "", "jose" to "pä ss 日本€")) {
                assertEquals(ServerError.WrongPassword, serverErrorOf { server.api("", user, password).openAddress() })
            }
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
