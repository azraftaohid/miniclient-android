package me.azraftaohid.miniclient.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTimeTest {

    @Test
    fun `times have hours only if needed`() {
        val times = listOf(-5L, 0L, 999L, 65_000L, 3_599_999L, 3_723_000L, 36_000_000L)
        assertEquals(listOf("0:00", "0:00", "0:00", "1:05", "59:59", "1:02:03", "10:00:00"), times.map(::formatTime))
    }
}
