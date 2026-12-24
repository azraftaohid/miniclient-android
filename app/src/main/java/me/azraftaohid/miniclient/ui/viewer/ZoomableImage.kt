package me.azraftaohid.miniclient.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.toSize
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Where an image is while the user zooms and moves it.
 *
 * @param image the size of the image in pixels
 */
internal class ZoomState(private val image: Size) {
    var scale by mutableFloatStateOf(1f)
        private set

    /** How far the image's center is from the center of the view. */
    var offset by mutableStateOf(Offset.Zero)
        private set

    var view by mutableStateOf(Size.Zero)
        private set

    fun resize(size: Size) {
        view = size
        offset = offset.inside(scale)
    }

    /** Zooms around [center], so that the same part of the image stays under the fingers. */
    fun transform(center: Offset, pan: Offset, zoom: Float) = moveTo(center, scale * zoom, pan)

    fun moveTo(center: Offset, newScale: Float, pan: Offset = Offset.Zero) {
        val target = newScale.coerceIn(1f, MAX_SCALE)
        val fromCenter = center - view.center
        offset = (fromCenter - (fromCenter - offset) * (target / scale) + pan).inside(target)
        scale = target
    }

    /** The image cannot be moved out of the view. */
    private fun Offset.inside(scale: Float): Offset {
        if (view.isEmpty() || image.isEmpty()) return Offset.Zero
        val fit = minOf(view.width / image.width, view.height / image.height) * scale
        val maxX = ((image.width * fit - view.width) / 2).coerceAtLeast(0f)
        val maxY = ((image.height * fit - view.height) / 2).coerceAtLeast(0f)
        return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
    }

    companion object {
        const val MAX_SCALE = 6f
        const val DOUBLE_TAP_SCALE = 3f
    }
}

/** Shows the whole image at first. Pinching and double taps zoom in up to six times. */
@Composable
internal fun ZoomableImage(image: ImageBitmap, description: String, background: Color, modifier: Modifier = Modifier) {
    val zoom = remember(image) { ZoomState(Size(image.width.toFloat(), image.height.toFloat())) }
    val scope = rememberCoroutineScope()
    var animation by remember { mutableStateOf<Job?>(null) }
    Box(
        modifier
            .fillMaxSize()
            .background(background)
            .clipToBounds()
            .onSizeChanged { zoom.resize(it.toSize()) }
            .pointerInput(zoom) {
                detectTransformGestures { center, pan, change, _ ->
                    animation?.cancel()
                    zoom.transform(center, pan, change)
                }
            }
            .pointerInput(zoom) {
                detectTapGestures(
                    onDoubleTap = { position ->
                        val target = if (zoom.scale > 1f) 1f else ZoomState.DOUBLE_TAP_SCALE
                        animation?.cancel()
                        animation = scope.launch {
                            animate(zoom.scale, target) { value, _ -> zoom.moveTo(position, value) }
                        }
                    },
                )
            }
            .testTag("viewer_image")
            .semantics { stateDescription = "Zoom ${(zoom.scale * 100).roundToInt()}%" },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            image,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        )
    }
}
