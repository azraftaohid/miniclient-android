package me.azraftaohid.miniclient.ui.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import me.azraftaohid.miniclient.ui.common.rememberCopier
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

private val codeStyle = TextStyle(
    fontFamily = MonoFontFamily,
    fontSize = 13.sp,
    lineHeight = 20.sp,
    // Without this, a row would be lower than a line inside a wrapped row.
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)
private val contentPadding = 14.dp
private val gutterSpace = 12.dp

private class SyntaxPalette(
    val comment: Color,
    val key: Color,
    val string: Color,
    val number: Color,
    val keyword: Color,
    val match: Color,
    val currentMatch: Color,
    val onMatch: Color,
) {
    fun styleOf(kind: TokenKind): SpanStyle = when (kind) {
        TokenKind.COMMENT -> SpanStyle(comment)
        TokenKind.KEY -> SpanStyle(key, fontWeight = FontWeight.Medium)
        TokenKind.STRING -> SpanStyle(string)
        TokenKind.NUMBER -> SpanStyle(number)
        TokenKind.KEYWORD -> SpanStyle(keyword, fontWeight = FontWeight.SemiBold)
        TokenKind.TYPE -> SpanStyle(key)
    }
}

private val darkPalette = SyntaxPalette(
    comment = Color(0xFF7E868F),
    key = Color(0xFF39BAE6),
    string = Color(0xFFAAD94C),
    number = Color(0xFFD2A6FF),
    keyword = Color(0xFFFF8F40),
    match = Color(0xFFB08A3E),
    currentMatch = Color(0xFFFFD173),
    onMatch = Color(0xFF0D1017),
)

private val lightPalette = SyntaxPalette(
    comment = Color(0xFF667085),
    key = Color(0xFF0B6E99),
    string = Color(0xFF2E7D32),
    number = Color(0xFF7B1FA2),
    keyword = Color(0xFFC94A00),
    match = Color(0xFFFFE9A8),
    currentMatch = Color(0xFFFFB300),
    onMatch = Color(0xFF1B2028),
)

/** Shows text of any size as a list of rows, of which only the visible ones exist (`VIEW-03`). */
@Composable
internal fun TextFileView(
    content: TextContent,
    wordWrap: Boolean,
    lineNumbers: Boolean,
    find: FindState?,
    viewModel: ViewerViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        if (find != null) FindBar(find, viewModel)
        InfoBar(content)
        Rows(content, wordWrap, lineNumbers, find)
    }
}

@Composable
private fun InfoBar(content: TextContent) {
    val copy = rememberCopier()
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val lines = content.rows.lineCount
            Text(
                listOfNotNull(
                    content.language.uppercase(Locale.ROOT),
                    if (lines == 1) "1 line" else String.format(Locale.US, "%,d lines", lines),
                    "not UTF-8, view only".takeIf { !content.isEditable },
                ).joinToString(" • "),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f).testTag("viewer_info"),
            )
            TextButton(
                onClick = { copy("Text", content.rows.text) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("viewer_copy_all"),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.primary),
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, Modifier.size(16.dp))
                Text("Copy all", Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun FindBar(find: FindState, viewModel: ViewerViewModel) {
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    // After a rotation, the keyboard should not open again.
    LaunchedEffect(Unit) { if (find.query.isEmpty()) focus.requestFocus() }
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = find.query,
            onValueChange = viewModel::find,
            placeholder = { Text("Find") },
            singleLine = true,
            shape = CircleShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceContainer,
                unfocusedContainerColor = colors.surfaceContainer,
                focusedBorderColor = colors.primary,
                unfocusedBorderColor = colors.outline,
            ),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { viewModel.findNext() }),
            suffix = {
                Text(
                    find.countText(),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                    color = colors.primary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("find_count"),
                )
            },
            modifier = Modifier.weight(1f).focusRequester(focus).testTag("find_field"),
        )
        val hasMatches = !(find.matches == null || find.matches.isEmpty())
        IconButton(viewModel::findPrevious, Modifier.testTag("find_previous"), enabled = hasMatches) {
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Previous match")
        }
        IconButton(viewModel::findNext, Modifier.testTag("find_next"), enabled = hasMatches) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Next match")
        }
        IconButton(viewModel::closeFind, Modifier.testTag("find_close")) {
            Icon(Icons.Filled.Close, contentDescription = "Close the find bar")
        }
    }
}

/** Empty while there is nothing to search for, or the search is still running. */
internal fun FindState.countText(): String = when {
    query.isEmpty() || matches == null -> ""
    matches.isEmpty() -> "0 matches"
    else -> "${current + 1} / ${matches.size}"
}

@Composable
private fun Rows(content: TextContent, wordWrap: Boolean, lineNumbers: Boolean, find: FindState?) {
    val rows = content.rows
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // Measured over many characters, because the result is rounded.
    val charWidth = remember(measurer, density) { measurer.measure("0".repeat(100), codeStyle).size.width / 100f }
    val lineHeight = with(density) { codeStyle.lineHeight.toPx() }
    val gutter = if (lineNumbers) with(density) { (charWidth * rows.lineCount.toString().length).toDp() } + gutterSpace else 0.dp
    val listState = rememberLazyListState()
    val sideways = rememberScrollState()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewWidth = with(density) { maxWidth.toPx() }
        val viewHeight = with(density) { maxHeight.toPx() }
        val padding = with(density) { contentPadding.toPx() }
        val gutterWidth = with(density) { gutter.toPx() }

        // Saved, so that a rotation does not jump back to the match.
        var lastJump by rememberSaveable { mutableIntStateOf(0) }
        LaunchedEffect(find?.jumps) {
            // The next find bar counts from 0 again.
            if (find == null) lastJump = 0
            val matches = find?.matches ?: return@LaunchedEffect
            if (find.jumps == lastJump || matches.isEmpty()) return@LaunchedEffect
            lastJump = find.jumps
            val offset = matches[find.current]
            val row = rows.rowAt(offset)
            val columns = rows.columnsBetween(rows.start(row), offset)
            // A row can be higher than the screen if it is wrapped.
            val columnsPerLine = ((viewWidth - 2 * padding - gutterWidth) / charWidth).toInt().coerceAtLeast(1)
            val linesAbove = if (wordWrap) columns / columnsPerLine else 0
            listState.scrollToItem(row, (linesAbove * lineHeight - viewHeight / 3).toInt())
            if (!wordWrap) sideways.scrollTo((gutterWidth + columns * charWidth - viewWidth / 2).toInt().coerceAtLeast(0))
        }

        // The rows on the screen change while scrolling, so they cannot decide how wide the list is.
        val width = with(density) { ((rows.maxColumns + 2) * charWidth).toDp() } + gutter + contentPadding * 2
        SelectionContainer {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(contentPadding),
                modifier = if (wordWrap) {
                    Modifier.fillMaxSize().testTag("viewer_text")
                } else {
                    Modifier.testTag("viewer_text").horizontalScroll(sideways).width(maxOf(width, maxWidth))
                },
            ) {
                items(rows.size) { row -> TextRow(content, row, gutter, wordWrap, find) }
            }
        }
    }
}

/** @param gutter the space for line numbers, or 0 to show none */
@Composable
private fun TextRow(
    content: TextContent,
    row: Int,
    gutter: Dp,
    wordWrap: Boolean,
    find: FindState?,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val text = remember(content, row, isDark, find) {
        styledRow(content, row, find, if (isDark) darkPalette else lightPalette)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        if (gutter > 0.dp) {
            DisableSelection {
                Text(
                    content.rows.lineNumber(row)?.toString().orEmpty(),
                    style = codeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    softWrap = false,
                    modifier = Modifier.width(gutter).padding(end = gutterSpace),
                )
            }
        }
        Text(
            text,
            style = codeStyle,
            color = MaterialTheme.colorScheme.onSurface,
            softWrap = wordWrap,
            modifier = Modifier.weight(1f).testTag("row_$row"),
        )
    }
}

private fun styledRow(content: TextContent, row: Int, find: FindState?, palette: SyntaxPalette): AnnotatedString {
    val start = content.rows.start(row)
    val end = content.rows.end(row)
    return buildAnnotatedString {
        append(content.rows.text.substring(start, end))
        /** Styles the part of a range that is in this row. */
        fun style(style: SpanStyle, from: Int, to: Int) =
            addStyle(style, maxOf(from, start) - start, minOf(to, end) - start)

        val tokens = content.tokens
        var token = tokens.binarySearch { if (it.end <= start) -1 else 1 }.inv()
        while (token < tokens.size && tokens[token].start < end) {
            tokens[token].run { style(palette.styleOf(kind), this.start, this.end) }
            token++
        }

        val matches = find?.matches ?: return@buildAnnotatedString
        val length = find.query.length
        var match = matches.binarySearch(start - length + 1).let { if (it < 0) it.inv() else it }
        while (match < matches.size && matches[match] < end) {
            val background = if (match == find.current) palette.currentMatch else palette.match
            style(SpanStyle(palette.onMatch, background = background), matches[match], matches[match] + length)
            match++
        }
    }
}
