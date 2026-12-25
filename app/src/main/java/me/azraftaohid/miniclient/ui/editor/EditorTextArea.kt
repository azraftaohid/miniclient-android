package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import me.azraftaohid.miniclient.ui.theme.JetBrainsMonoFontFamily

internal val editorStyle = TextStyle(
    fontFamily = JetBrainsMonoFontFamily,
    fontSize = 14.sp,
    lineHeight = 22.sp,
    // Otherwise the first line would be lower than the others.
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)
private val gutterSpace = 12.dp

/** More than the lines on a screen, so that scrolling does not measure a number twice. */
private const val CACHED_NUMBERS = 128

/** The number of characters from which on [LongTextField] is used. */
private const val LONG_TEXT = 50_000

/** Where the lines of a text begin. Counts the line breaks of the text, not those from wrapping. */
internal class LineStarts(text: CharSequence) {
    private val starts: IntArray

    init {
        var found = IntArray(256)
        var size = 1
        for (index in text.indices) {
            if (text[index] != '\n') continue
            if (size == found.size) found = found.copyOf(size * 2)
            found[size++] = index + 1
        }
        starts = found.copyOf(size)
    }

    val count: Int get() = starts.size

    /** The number of the line that begins at [offset], from 1, or null if a wrapped line goes on there. */
    fun numberAt(offset: Int): Int? = starts.binarySearch(offset).takeIf { it >= 0 }?.plus(1)
}

/** The lines of a text field as they are drawn, including those from wrapping. Positions are in pixels from the top. */
internal interface VisualLines {
    val count: Int
    fun lineAt(y: Float): Int
    fun top(line: Int): Float
    fun baseline(line: Int): Float

    /** Where the line begins in the text. */
    fun start(line: Int): Int

    /** The line that shows the character at [offset], and how far that is from the left. */
    fun lineOf(offset: Int): Int
    fun x(offset: Int): Float
}

private class ComposeLines(private val layout: TextLayoutResult) : VisualLines {
    override val count get() = layout.lineCount
    override fun lineAt(y: Float) = layout.getLineForVerticalPosition(y)
    override fun top(line: Int) = layout.getLineTop(line)
    override fun baseline(line: Int) = layout.getLineBaseline(line)
    override fun start(line: Int) = layout.getLineStart(line)
    override fun lineOf(offset: Int) = layout.getLineForOffset(offset.coerceAtMost(layout.layoutInput.text.length))
    override fun x(offset: Int) =
        layout.getHorizontalPosition(offset.coerceAtMost(layout.layoutInput.text.length), usePrimaryDirection = true)
}

/** What a text field tells the line numbers, which read it only while they are drawn. */
@Stable
internal class EditorViewport {
    var lines: () -> VisualLines? by mutableStateOf({ null })
    var scroll: () -> Int by mutableStateOf({ 0 })

    /** Shows the place that is so many pixels from the left and the top, about in the middle. */
    var showAt: suspend (x: Float, y: Float) -> Unit by mutableStateOf({ _, _ -> })
}

/**
 * The text field and its line numbers.
 *
 * @param jumps scrolls to the selection whenever this changes. The field itself does that only while it has the focus.
 */
@Composable
internal fun EditorTextArea(
    text: TextFieldState,
    lineNumbers: Boolean,
    wordWrap: Boolean,
    jumps: Int,
    modifier: Modifier = Modifier,
) {
    val viewport = remember(text) { EditorViewport() }
    // It stays so, because changing back and forth would close the keyboard.
    var isLong by rememberSaveable(text) { mutableStateOf(text.text.length > LONG_TEXT) }
    LaunchedEffect(text) {
        snapshotFlow { text.text.length > LONG_TEXT }.first { it }
        isLong = true
    }
    // Saved, so that a rotation does not jump back.
    var lastJump by rememberSaveable(text) { mutableIntStateOf(jumps) }
    LaunchedEffect(jumps) {
        if (jumps == lastJump) return@LaunchedEffect
        lastJump = jumps
        // A replacement has to be laid out first.
        withFrameNanos {}
        val lines = viewport.lines() ?: return@LaunchedEffect
        val offset = text.selection.min
        viewport.showAt(lines.x(offset), lines.top(lines.lineOf(offset)))
    }
    Row(modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (lineNumbers) Gutter(text, viewport)
        val field = Modifier.weight(1f).fillMaxHeight()
        if (isLong) {
            LongTextField(text, viewport, wordWrap, jumps, field.testTag("editor_long_text"))
        } else {
            ShortTextField(text, viewport, wordWrap, field)
        }
    }
}

@Composable
private fun ShortTextField(
    text: TextFieldState,
    viewport: EditorViewport,
    wordWrap: Boolean,
    modifier: Modifier = Modifier,
) {
    val down = rememberScrollState()
    val sideways = rememberScrollState()
    BoxWithConstraints(modifier) {
        val width = maxWidth
        LaunchedEffect(viewport) {
            viewport.showAt = { x, y ->
                down.scrollTo((y - down.viewportSize / 3).toInt())
                sideways.scrollTo((x - sideways.viewportSize / 2).toInt())
            }
        }
        // The field stays the same when the setting changes, and keeps the keyboard.
        Box(Modifier.fillMaxSize().then(if (wordWrap) Modifier else Modifier.horizontalScroll(sideways))) {
            BasicTextField(
                state = text,
                modifier = Modifier.fillMaxHeight().widthIn(min = width).testTag("editor_text"),
                textStyle = editorStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                onTextLayout = { layout ->
                    viewport.lines = { layout()?.let(::ComposeLines) }
                    viewport.scroll = { down.value }
                },
                scrollState = down,
            )
        }
    }
}

/**
 * Draws the numbers of the visible lines, and nothing else (`VIEW-03`). Everything that changes while scrolling is read
 * only when it draws, so nothing is composed or measured again.
 */
@Composable
private fun Gutter(text: TextFieldState, viewport: EditorViewport) {
    val starts by remember(text) { derivedStateOf { LineStarts(text.text) } }
    val digits by remember(text) { derivedStateOf { starts.count.toString().length.coerceAtLeast(2) } }
    val measurer = rememberTextMeasurer(CACHED_NUMBERS)
    val density = LocalDensity.current
    val style = editorStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val width = remember(measurer, density, digits) { measurer.measure("0".repeat(digits), editorStyle).size.width }
    Spacer(
        Modifier
            .testTag("editor_gutter")
            .padding(end = gutterSpace)
            .width(with(density) { width.toDp() })
            .fillMaxHeight()
            .clipToBounds()
            .drawBehind {
                val lines = viewport.lines() ?: return@drawBehind
                val top = viewport.scroll().toFloat()
                for (line in lines.lineAt(top) until lines.count) {
                    if (lines.top(line) - top >= size.height) break
                    val number = measurer.measure((starts.numberAt(lines.start(line)) ?: continue).toString(), style)
                    drawText(number, topLeft = Offset(size.width - number.size.width, lines.baseline(line) - top - number.firstBaseline))
                }
            },
    )
}
