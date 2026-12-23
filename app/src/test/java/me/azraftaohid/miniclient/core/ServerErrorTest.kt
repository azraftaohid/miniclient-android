package me.azraftaohid.miniclient.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerErrorTest {

    @Test
    fun `the server's own explanation is shown if there is one`() {
        assertEquals("Upload not allowed (error 403)", ServerError.Http(403, "Upload not allowed").message)
        assertEquals("The server answered with error 500.", ServerError.Http(500, null).message)
        assertEquals("The server answered with error 500.", ServerError.Http(500, " ").message)
    }

    @Test
    fun `limits are shown in readable units`() {
        assertEquals("This is larger than the limit of 4.0 MiB.", ServerError.TooLarge(Limits.VIEW_TEXT).message)
    }
}
