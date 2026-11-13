package com.example.util

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

object SyntaxHighlighter {

    data class SyntaxPalette(
        val keyword: Color,
        val string: Color,
        val comment: Color,
        val number: Color,
        val typeOrKey: Color,
        val searchHighlightBg: Color,
        val searchHighlightFg: Color
    )

    val DarkPalette = SyntaxPalette(
        keyword = Color(0xFFFF8F40),
        string = Color(0xFFAAD94C),
        comment = Color(0xFF636A72),
        number = Color(0xFFD2A6FF),
        typeOrKey = Color(0xFF39BAE6),
        searchHighlightBg = Color(0xFFE6B450),
        searchHighlightFg = Color(0xFF0D1017)
    )

    val LightPalette = SyntaxPalette(
        keyword = Color(0xFFC94A00),
        string = Color(0xFF2E7D32),
        comment = Color(0xFF7A8699),
        number = Color(0xFF7B1FA2),
        typeOrKey = Color(0xFF0B6E99),
        searchHighlightBg = Color(0xFFFFD54F),
        searchHighlightFg = Color(0xFF1B2028)
    )

    private val commonKeywords = setOf(
        "fn", "fun", "val", "var", "let", "mut", "const", "pub", "struct", "enum", "impl",
        "trait", "class", "interface", "object", "data", "sealed", "if", "else", "when", "match",
        "for", "while", "loop", "return", "break", "continue", "import", "package", "use", "mod",
        "async", "await", "suspend", "try", "catch", "finally", "throw", "true", "false", "null",
        "nil", "None", "Some", "Ok", "Err", "def", "from", "as", "in", "is", "not", "and", "or",
        "function", "export", "default", "switch", "case", "SELECT", "FROM", "WHERE", "INSERT",
        "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN", "ORDER", "BY", "LIMIT"
    )

    private val stringRegex = Regex("""("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')""")
    private val lineCommentRegex = Regex("""(//[^\n]*|#[^\n]*)""")
    private val blockCommentRegex = Regex("""(/\*[\s\S]*?\*/)""")
    private val numberRegex = Regex("""\b(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)\b""")
    private val jsonYamlKeyRegex = Regex("""^\s*("?[A-Za-z0-9_.-]+"?)\s*:""", RegexOption.MULTILINE)
    private val wordRegex = Regex("""\b[A-Za-z_][A-Za-z0-9_]*\b""")
    private val xmlTagRegex = Regex("""</?[A-Za-z0-9_:-]+(?:\s|>|/>)""")

    fun highlight(
        code: String,
        language: String,
        isDark: Boolean,
        searchQuery: String = ""
    ): AnnotatedString {
        if (code.length > 150_000) {
            return buildAnnotatedString {
                append(code)
                applySearchHighlight(this, code, searchQuery, if (isDark) DarkPalette else LightPalette)
            }
        }
        val palette = if (isDark) DarkPalette else LightPalette
        return buildAnnotatedString {
            append(code)

            if (language in setOf("yaml", "json", "toml", "ini")) {
                jsonYamlKeyRegex.findAll(code).forEach { match ->
                    val g = match.groups[1] ?: return@forEach
                    addStyle(SpanStyle(color = palette.typeOrKey, fontWeight = FontWeight.Medium), g.range.first, g.range.last + 1)
                }
            } else if (language in setOf("xml", "html")) {
                xmlTagRegex.findAll(code).forEach { match ->
                    addStyle(SpanStyle(color = palette.typeOrKey, fontWeight = FontWeight.Medium), match.range.first, match.range.last + 1)
                }
            } else {
                wordRegex.findAll(code).forEach { match ->
                    val word = match.value
                    if (word in commonKeywords) {
                        addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold), match.range.first, match.range.last + 1)
                    } else if (word.first().isUpperCase()) {
                        addStyle(SpanStyle(color = palette.typeOrKey), match.range.first, match.range.last + 1)
                    }
                }
            }

            numberRegex.findAll(code).forEach { match ->
                addStyle(SpanStyle(color = palette.number), match.range.first, match.range.last + 1)
            }

            stringRegex.findAll(code).forEach { match ->
                addStyle(SpanStyle(color = palette.string), match.range.first, match.range.last + 1)
            }

            if (language != "json") {
                lineCommentRegex.findAll(code).forEach { match ->
                    if (language in setOf("python", "sh", "yaml", "toml", "ini", "makefile", "dockerfile", "ruby") ||
                        match.value.startsWith("//")
                    ) {
                        addStyle(SpanStyle(color = palette.comment), match.range.first, match.range.last + 1)
                    }
                }
                blockCommentRegex.findAll(code).forEach { match ->
                    addStyle(SpanStyle(color = palette.comment), match.range.first, match.range.last + 1)
                }
            }

            applySearchHighlight(this, code, searchQuery, palette)
        }
    }

    private fun applySearchHighlight(
        builder: AnnotatedString.Builder,
        code: String,
        query: String,
        palette: SyntaxPalette
    ) {
        if (query.isBlank()) return
        var startIdx = 0
        while (true) {
            val found = code.indexOf(query, startIdx, ignoreCase = true)
            if (found < 0) break
            builder.addStyle(
                SpanStyle(
                    background = palette.searchHighlightBg,
                    color = palette.searchHighlightFg,
                    fontWeight = FontWeight.Bold
                ),
                found,
                found + query.length
            )
            startIdx = found + query.length
        }
    }
}
