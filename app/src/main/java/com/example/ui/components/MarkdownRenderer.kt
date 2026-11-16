package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalIsDarkTheme
import com.example.util.SyntaxHighlighter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class MathBlock(val latex: String) : MarkdownBlock
    data class Blockquote(val lines: List<String>) : MarkdownBlock
    data class BulletItem(val text: String, val orderedPrefix: String? = null) : MarkdownBlock
    data class TaskItem(val checked: Boolean, val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object Divider : MarkdownBlock
}

private val headingRegex = Regex("""^(#{1,6})\s+(.*)$""")
private val taskRegex = Regex("""^[-*+]\s+\[([ xX])\]\s+(.*)$""")
private val bulletRegex = Regex("""^[-*+]\s+(.*)$""")
private val orderedRegex = Regex("""^(\d+\.)\s+(.*)$""")

fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        if (trimmed.startsWith("```")) {
            val lang = trimmed.removePrefix("```").trim().lowercase()
            i++
            val codeLines = mutableListOf<String>()
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size) i++
            val body = codeLines.joinToString("\n")
            if (lang == "math") {
                blocks.add(MarkdownBlock.MathBlock(body))
            } else {
                blocks.add(MarkdownBlock.CodeBlock(lang, body))
            }
            continue
        }

        if (trimmed.startsWith("$$")) {
            if (trimmed.length > 4 && trimmed.endsWith("$$")) {
                blocks.add(MarkdownBlock.MathBlock(trimmed.removeSurrounding("$$").trim()))
                i++
            } else {
                i++
                val mathLines = mutableListOf<String>()
                while (i < lines.size && !lines[i].trim().endsWith("$$")) {
                    mathLines.add(lines[i])
                    i++
                }
                if (i < lines.size) {
                    val last = lines[i].trim().removeSuffix("$$").trim()
                    if (last.isNotEmpty()) mathLines.add(last)
                    i++
                }
                blocks.add(MarkdownBlock.MathBlock(mathLines.joinToString("\n")))
            }
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            blocks.add(MarkdownBlock.Divider)
            i++
            continue
        }

        val headingMatch = headingRegex.matchEntire(trimmed)
        if (headingMatch != null) {
            blocks.add(
                MarkdownBlock.Heading(
                    level = headingMatch.groupValues[1].length,
                    text = headingMatch.groupValues[2].trim()
                )
            )
            i++
            continue
        }

        if (trimmed.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1])) {
            val headers = splitTableRow(trimmed)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().contains('|') && lines[i].trim().isNotEmpty()) {
                rows.add(splitTableRow(lines[i].trim()))
                i++
            }
            blocks.add(MarkdownBlock.Table(headers, rows))
            continue
        }

        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            blocks.add(MarkdownBlock.Blockquote(quoteLines))
            continue
        }

        val taskMatch = taskRegex.matchEntire(trimmed)
        if (taskMatch != null) {
            blocks.add(
                MarkdownBlock.TaskItem(
                    checked = taskMatch.groupValues[1].equals("x", ignoreCase = true),
                    text = taskMatch.groupValues[2]
                )
            )
            i++
            continue
        }

        val bulletMatch = bulletRegex.matchEntire(trimmed)
        if (bulletMatch != null) {
            blocks.add(MarkdownBlock.BulletItem(bulletMatch.groupValues[1]))
            i++
            continue
        }

        val orderedMatch = orderedRegex.matchEntire(trimmed)
        if (orderedMatch != null) {
            blocks.add(
                MarkdownBlock.BulletItem(
                    text = orderedMatch.groupValues[2],
                    orderedPrefix = orderedMatch.groupValues[1]
                )
            )
            i++
            continue
        }

        val paraLines = mutableListOf<String>()
        while (i < lines.size) {
            val cur = lines[i].trim()
            if (cur.isEmpty() ||
                cur.startsWith("#") ||
                cur.startsWith("```") ||
                cur.startsWith("$$") ||
                cur.startsWith(">") ||
                cur == "---" || cur == "***" || cur == "___" ||
                bulletRegex.matches(cur) ||
                orderedRegex.matches(cur) ||
                (cur.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1]))
            ) {
                break
            }
            paraLines.add(cur)
            i++
        }
        if (paraLines.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paraLines.joinToString(" ")))
        } else {
            i++
        }
    }
    return blocks
}

private fun isTableSeparator(line: String): Boolean {
    val trimmed = line.trim().trim('|')
    if (trimmed.isEmpty()) return false
    return trimmed.split('|').all { cell ->
        val c = cell.trim()
        c.isNotEmpty() && c.all { it == '-' || it == ':' }
    }
}

private fun splitTableRow(row: String): List<String> {
    return row.trim().trim('|').split('|').map {
        it.trim().replace("<br>", "\n", ignoreCase = true)
            .replace("<br/>", "\n", ignoreCase = true)
            .replace("<br />", "\n", ignoreCase = true)
    }
}

@Composable
fun MarkdownDocumentView(
    markdown: String,
    modifier: Modifier = Modifier,
    isDark: Boolean = LocalIsDarkTheme.current
) {
    val blocks by produceState(initialValue = emptyList(), markdown) {
        value = withContext(Dispatchers.Default) {
            parseMarkdownBlocks(markdown)
        }
    }
    val clipboard = LocalClipboardManager.current
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceVariant
    val linkColor = MaterialTheme.colorScheme.secondary

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.headlineMedium
                            2 -> MaterialTheme.typography.headlineSmall
                            3 -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.titleMedium
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = formatInlineMarkdown(block.text, inlineCodeBg, linkColor),
                            style = style,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (block.level <= 2) {
                            HorizontalDivider(
                                modifier = Modifier.padding(top = 4.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                    }

                    is MarkdownBlock.Paragraph -> {
                        Text(
                            text = formatInlineMarkdown(block.text, inlineCodeBg, linkColor),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    is MarkdownBlock.Blockquote -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp)
                                )
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .padding(vertical = 2.dp)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .fillMaxWidth()
                                    .height(24.dp)
                            )
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                block.lines.forEach { qLine ->
                                    Text(
                                        text = formatInlineMarkdown(qLine, inlineCodeBg, linkColor),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    is MarkdownBlock.CodeBlock -> {
                        val highlighted by produceState(
                            initialValue = AnnotatedString(block.code),
                            block.code,
                            block.language,
                            isDark
                        ) {
                            value = withContext(Dispatchers.Default) {
                                SyntaxHighlighter.highlight(block.code, block.language, isDark)
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isDark) Color(0xFF0A0D12) else Color(0xFF1E2430),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color.White.copy(alpha = 0.05f))
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = block.language.ifBlank { "code" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF9AA5B1)
                                    )
                                    IconButton(
                                        onClick = { clipboard.setText(AnnotatedString(block.code)) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentCopy,
                                            contentDescription = "Copy code block",
                                            tint = Color(0xFF9AA5B1),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = highlighted,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    color = Color(0xFFE6E1CF),
                                    modifier = Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(12.dp)
                                )
                            }
                        }
                    }

                    is MarkdownBlock.MathBlock -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = block.latex,
                                fontFamily = FontFamily.Serif,
                                fontStyle = FontStyle.Italic,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(14.dp)
                            )
                        }
                    }

                    is MarkdownBlock.BulletItem -> {
                        Row(
                            modifier = Modifier.padding(start = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = block.orderedPrefix ?: "•",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = formatInlineMarkdown(block.text, inlineCodeBg, linkColor),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    is MarkdownBlock.TaskItem -> {
                        Row(
                            modifier = Modifier.padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (block.checked) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                contentDescription = if (block.checked) "Checked" else "Unchecked",
                                tint = if (block.checked) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = formatInlineMarkdown(block.text, inlineCodeBg, linkColor),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    is MarkdownBlock.Table -> {
                        val hScroll = rememberScrollState()
                        val borderColor = MaterialTheme.colorScheme.outlineVariant
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(hScroll)
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                        ) {
                            Row(
                                modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                block.headers.forEach { header ->
                                    Text(
                                        text = formatInlineMarkdown(header, inlineCodeBg, linkColor),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .width(140.dp)
                                            .padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                }
                            }
                            block.rows.forEachIndexed { rIdx, row ->
                                HorizontalDivider(color = borderColor)
                                val bg = if (rIdx % 2 == 1) {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                } else {
                                    Color.Transparent
                                }
                                Row(modifier = Modifier.background(bg)) {
                                    for (cIdx in block.headers.indices) {
                                        val cellText = row.getOrElse(cIdx) { "" }
                                        Text(
                                            text = formatInlineMarkdown(cellText, inlineCodeBg, linkColor),
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier
                                                .width(140.dp)
                                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    MarkdownBlock.Divider -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                }
            }
        }
    }
}

private fun formatInlineMarkdown(
    text: String,
    inlineCodeBg: Color,
    linkColor: Color
): AnnotatedString {
    return buildAnnotatedString {
        var idx = 0
        while (idx < text.length) {
            when {
                text[idx] == '`' -> {
                    val end = text.indexOf('`', idx + 1)
                    if (end > idx) {
                        val content = text.substring(idx + 1, end)
                        pushStyle(
                            SpanStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                background = inlineCodeBg,
                                fontSize = 13.sp
                            )
                        )
                        append(" $content ")
                        pop()
                        idx = end + 1
                    } else {
                        append(text[idx])
                        idx++
                    }
                }
                text.startsWith("**", idx) -> {
                    val end = text.indexOf("**", idx + 2)
                    if (end > idx) {
                        pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                        append(text.substring(idx + 2, end))
                        pop()
                        idx = end + 2
                    } else {
                        append("**")
                        idx += 2
                    }
                }
                text.startsWith("~~", idx) -> {
                    val end = text.indexOf("~~", idx + 2)
                    if (end > idx) {
                        pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                        append(text.substring(idx + 2, end))
                        pop()
                        idx = end + 2
                    } else {
                        append("~~")
                        idx += 2
                    }
                }
                text[idx] == '*' -> {
                    val end = text.indexOf('*', idx + 1)
                    if (end > idx) {
                        pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                        append(text.substring(idx + 1, end))
                        pop()
                        idx = end + 1
                    } else {
                        append('*')
                        idx++
                    }
                }
                text[idx] == '[' -> {
                    val closeBracket = text.indexOf(']', idx + 1)
                    if (closeBracket > idx && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                        val closeParen = text.indexOf(')', closeBracket + 2)
                        if (closeParen > closeBracket) {
                            val label = text.substring(idx + 1, closeBracket)
                            pushStyle(
                                SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline
                                )
                            )
                            append(label)
                            pop()
                            idx = closeParen + 1
                        } else {
                            append('[')
                            idx++
                        }
                    } else {
                        append('[')
                        idx++
                    }
                }
                text[idx] == '$' && (idx == 0 || text[idx - 1] != '\\') -> {
                    val end = text.indexOf('$', idx + 1)
                    if (end > idx + 1 && !text.substring(idx + 1, end).contains('\n')) {
                        pushStyle(SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic))
                        append(text.substring(idx + 1, end))
                        pop()
                        idx = end + 1
                    } else {
                        append('$')
                        idx++
                    }
                }
                else -> {
                    append(text[idx])
                    idx++
                }
            }
        }
    }
}
