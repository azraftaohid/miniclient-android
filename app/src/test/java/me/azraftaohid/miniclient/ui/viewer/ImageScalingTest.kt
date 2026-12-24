package me.azraftaohid.miniclient.ui.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageScalingTest {

    @Test
    fun `both sides are scaled by the same factor`() {
        assertEquals(4096 to 3072, fitInto(8192, 6144, 4096, 4096))
        assertEquals(1024 to 4096, fitInto(5000, 20_000, 4096, 4096))
        // A very wide, a very tall and an A4 page (VIEW-04).
        assertEquals(2200 to 220, fitInto(2000, 200, 2200, 3200))
        assertEquals(320 to 3200, fitInto(200, 2000, 2200, 3200))
        assertEquals(2200 to 3113, fitInto(595, 842, 2200, 3200))
        assertEquals("Nothing disappears", 4096 to 1, fitInto(100_000, 1, 4096, 4096))
    }

    @Test
    fun `zooming keeps the point under the fingers, within limits`() {
        val zoom = ZoomState(Size(1000f, 1000f)).apply { resize(Size(100f, 200f)) }
        zoom.transform(center = Offset(75f, 100f), pan = Offset.Zero, zoom = 2f)
        assertEquals(2f, zoom.scale)
        assertEquals(Offset(-25f, 0f), zoom.offset)

        zoom.transform(Offset(50f, 100f), pan = Offset(-1_000f, 1_000f), zoom = 1f)
        assertEquals("The image stays in view", Offset(-50f, 0f), zoom.offset)
        zoom.transform(Offset(50f, 100f), Offset.Zero, zoom = 100f)
        assertEquals(6f, zoom.scale)
        zoom.transform(Offset(0f, 0f), Offset.Zero, zoom = 0.001f)
        assertEquals(1f to 0f, zoom.scale to zoom.offset.getDistance())
    }
}
