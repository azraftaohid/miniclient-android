package me.azraftaohid.miniclient.ui.viewer

internal enum class TokenKind { COMMENT, KEY, STRING, NUMBER, KEYWORD, TYPE }

/** A part of the text that has its own color. */
internal class Token(val kind: TokenKind, val start: Int, val end: Int)

/** Finds what to color in source code. It knows no language well, but most of them a little. */
internal object SyntaxHighlighter {
    /** Longer texts are shown without colors (`VIEW-03`). */
    const val MAX_LENGTH = 150_000

    private val keywords = setOf(
        "fn", "fun", "val", "var", "let", "mut", "const", "pub", "struct", "enum", "impl",
        "trait", "class", "interface", "object", "data", "sealed", "if", "else", "when", "match",
        "for", "while", "loop", "return", "break", "continue", "import", "package", "use", "mod",
        "async", "await", "suspend", "try", "catch", "finally", "throw", "true", "false", "null",
        "nil", "None", "Some", "Ok", "Err", "def", "from", "as", "in", "is", "not", "and", "or",
        "function", "export", "default", "switch", "case", "SELECT", "FROM", "WHERE", "INSERT",
        "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN", "ORDER", "BY", "LIMIT",
    )

    // In prose, an apostrophe is not the start of a string.
    private val prose = setOf("txt", "markdown", "csv", "tsv")
    private val markup = setOf("xml", "html")
    private val keyValue = setOf("yaml", "json", "toml", "ini")
    private val hashComments = setOf("python", "sh", "yaml", "toml", "ini", "makefile", "dockerfile", "ruby")

    // Each has one capturing group. The possessive quantifiers keep long strings from overflowing the stack.
    // A string that is never closed goes on to the end of the line. An apostrophe can also stand alone.
    private const val STRING = """("(?:\\.|[^"\\\n])*+(?:"|$)|'(?:\\.|[^'\\\n]){0,1000}+')"""
    private const val NUMBER = """\b(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)\b"""
    private const val WORD = """\b([A-Za-z_][A-Za-z0-9_]*)\b"""
    private const val TAG = """(</?[A-Za-z0-9_:-]+|/?>)"""
    private const val KEY = """^[ \t]*(?:-[ \t]+)*+("(?:\\.|[^"\\\n])*+"|[A-Za-z0-9_.-]+)[ \t]*[:=]"""
    private const val HASH_COMMENT = """(#[^\n]*)"""

    // One that is never closed goes on to the end. Looking for its end again and again would take very long.
    private const val MARKUP_COMMENT = """(<!--[\s\S]*?(?:-->|\z))"""
    private const val SLASH_COMMENT = """(//[^\n]*|/\*[\s\S]*?(?:\*/|\z))"""

    /** Returns the tokens in order. They do not overlap. */
    fun tokens(code: String, language: String): List<Token> {
        if (code.length > MAX_LENGTH || language in prose) return emptyList()
        // At each place, the first pattern that fits wins. So a quote in a comment does not start a string.
        val patterns = buildList {
            when (language) {
                "json" -> Unit
                in markup -> add(TokenKind.COMMENT to MARKUP_COMMENT)
                in hashComments -> add(TokenKind.COMMENT to HASH_COMMENT)
                else -> add(TokenKind.COMMENT to SLASH_COMMENT)
            }
            if (language in keyValue) add(TokenKind.KEY to KEY)
            add(TokenKind.STRING to STRING)
            add(TokenKind.NUMBER to NUMBER)
            if (language in markup) add(TokenKind.KEY to TAG) else if (language !in keyValue) add(TokenKind.TYPE to WORD)
        }
        val pattern = Regex(patterns.joinToString("|") { it.second }, RegexOption.MULTILINE)
        return pattern.findAll(code).mapNotNull { match ->
            val index = patterns.indices.first { match.groups[it + 1] != null }
            val range = checkNotNull(match.groups[index + 1]).range
            val kind = if (patterns[index].second == WORD) kindOfWord(match.value) else patterns[index].first
            kind?.let { Token(it, range.first, range.last + 1) }
        }.toList()
    }

    private fun kindOfWord(word: String): TokenKind? = when {
        word in keywords -> TokenKind.KEYWORD
        word.first().isUpperCase() -> TokenKind.TYPE
        else -> null
    }
}
