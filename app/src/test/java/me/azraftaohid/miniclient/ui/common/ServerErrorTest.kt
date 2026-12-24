package me.azraftaohid.miniclient.ui.common

import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerErrorTest {

    private val address = ServerAddress(Scheme.HTTP, "nas", 8080)

    @Test
    fun `the browser opens other websites, but no links into other apps`() {
        assertEquals("https://a.example/x", ServerError.RedirectsElsewhere("https://a.example/x").browserUrl(address))
        assertNull(ServerError.RedirectsElsewhere("intent://x#Intent;end").browserUrl(address))
        assertNull(ServerError.RedirectsElsewhere("market://http://x").browserUrl(address))
        assertEquals("http://nas:8080/", ServerError.NotMiniserve.browserUrl(address))
        assertNull(ServerError.NotFound.browserUrl(address))
    }
}
