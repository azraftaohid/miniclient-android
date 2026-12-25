package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.ui.theme.JetBrainsMonoFontFamily

/** The symbols that are hard to reach on a phone's keyboard, in the order of the bar. */
internal val symbols: List<Char> = "{}()[]\"`#*-/=<>$\\".toList()

private val closingSymbols = mapOf('{' to '}', '(' to ')', '[' to ']', '"' to '"', '`' to '`')

/**
 * Types [symbol]. An opening one encloses the selection. Without a selection, it comes with the closing one, and the
 * cursor goes between them, if nothing follows that could belong into it. A closing one that is there already is
 * skipped instead of typed again.
 */
internal fun TextFieldState.insertSymbol(symbol: Char) = edit {
    val start = selection.min
    val end = selection.max
    val closing = closingSymbols[symbol]
    val content = asCharSequence()
    val next = content.getOrNull(end)
    val previous = content.getOrNull(start - 1)
    when {
        start < end && closing != null -> {
            // From the end, so that the first change does not move the second one.
            replace(end, end, closing.toString())
            replace(start, start, symbol.toString())
            selection = TextRange(start + 1, end + 1)
        }
        start == end && next == symbol && symbol in closingSymbols.values -> selection = TextRange(end + 1)
        start == end && closing != null && canPair(symbol, closing, previous, next) -> {
            replace(start, end, "$symbol$closing")
            selection = TextRange(start + 1)
        }
        else -> {
            replace(start, end, symbol.toString())
            selection = TextRange(start + 1)
        }
    }
}

private fun canPair(symbol: Char, closing: Char, previous: Char?, next: Char?): Boolean {
    val isFree = next == null || next.isWhitespace() || next in closingSymbols.values
    // After a word, a quote is more likely an end, and after another one, a code fence such as ``` is being typed.
    val isOpening = symbol != closing || previous == null || !(previous.isLetterOrDigit() || previous == symbol)
    return isFree && isOpening
}

/** Types one [indent]. If the selection has several lines, all of them are moved to the right. */
internal fun TextFieldState.insertIndent(indent: String) = edit {
    val start = selection.min
    val end = selection.max
    val selected = asCharSequence().substring(start, end)
    if ('\n' !in selected) {
        replace(start, end, indent)
        selection = TextRange(start + indent.length)
        return@edit
    }
    val lineStart = asCharSequence().lastIndexOf('\n', start - 1) + 1
    val lines = asCharSequence().substring(lineStart, end).split('\n')
    // Empty lines stay empty, and so does the last one if nothing in it is selected.
    val moved = lines.joinToString("\n") { line ->
        if (line.isEmpty()) line else indent + line
    }
    replace(lineStart, end, moved)
    selection = TextRange(lineStart, lineStart + moved.length)
}

/** A tab in files that need or already use tabs, and four spaces in others. */
internal fun indentFor(fileName: String, text: CharSequence): String {
    val needsTabs = FileTypes.language(fileName) in setOf("makefile", "go")
    return if (needsTabs || text.startsWith("\t") || text.contains("\n\t")) "\t" else "    "
}

@Composable
internal fun SymbolBar(text: TextFieldState, fileName: String, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.horizontalScroll(rememberScrollState()).testTag("symbol_bar")) {
            Key("Tab", "Indent", "symbol_indent") { text.insertIndent(indentFor(fileName, text.text)) }
            for (symbol in symbols) Key("$symbol", null, "symbol_$symbol") { text.insertSymbol(symbol) }
        }
    }
}

@Composable
private fun Key(label: String, description: String?, tag: String, onClick: () -> Unit) {
    TextButton(
        onClick,
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .testTag(tag)
            .semantics { description?.let { contentDescription = it } },
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) { Text(label, fontFamily = JetBrainsMonoFontFamily) }
}
