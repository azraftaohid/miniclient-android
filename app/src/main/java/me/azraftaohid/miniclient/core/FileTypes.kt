package me.azraftaohid.miniclient.core

import java.util.Locale

/** Which viewer opens a file. */
enum class ViewerKind {
    MARKDOWN,

    /** Plain text and source code. */
    TEXT,
    IMAGE,
    PDF,

    /** Audio and video. */
    MEDIA,

    /** Can only be downloaded or opened in a browser. */
    OTHER,
}

/**
 * What a file is, judged by its name. The `Content-Type` header decides only if the name says nothing
 * (`PROT-04`), because servers often send a generic type.
 */
object FileTypes {
    private const val UNKNOWN_MIME_TYPE = "application/octet-stream"

    private val markdownExtensions = setOf("md", "markdown", "mdx")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "heic", "heif")
    private val mediaExtensions = setOf("mp3", "wav", "ogg", "flac", "m4a", "mp4", "mkv", "webm", "mov", "avi")

    private val languagesByExtension = mapOf(
        "txt" to "txt", "text" to "txt", "log" to "txt", "csv" to "csv", "tsv" to "tsv",
        "yaml" to "yaml", "yml" to "yaml",
        "json" to "json", "jsonc" to "json", "jsonl" to "json",
        "toml" to "toml", "lock" to "toml",
        "xml" to "xml", "plist" to "xml", "svg" to "xml", "html" to "html", "htm" to "html",
        "ini" to "ini", "cfg" to "ini", "conf" to "ini", "properties" to "ini", "env" to "ini",
        "rs" to "rust", "py" to "python", "pyw" to "python", "pyi" to "python",
        "js" to "js", "mjs" to "js", "cjs" to "js", "jsx" to "js",
        "ts" to "ts", "mts" to "ts", "cts" to "ts", "tsx" to "ts",
        "c" to "c", "h" to "c", "cpp" to "cpp", "hpp" to "cpp", "cc" to "cpp", "cxx" to "cpp",
        "go" to "go", "java" to "java", "kt" to "kotlin", "kts" to "kotlin",
        "sh" to "sh", "bash" to "sh", "zsh" to "sh", "fish" to "sh",
        "css" to "css", "scss" to "scss", "sass" to "scss", "less" to "css",
        "sql" to "sql", "rb" to "ruby", "php" to "php", "lua" to "lua",
        "swift" to "swift", "dart" to "dart", "r" to "r", "scala" to "scala",
        "zig" to "zig", "nix" to "nix", "proto" to "proto", "graphql" to "graphql",
        "hcl" to "hcl", "tf" to "hcl", "cmake" to "cmake", "diff" to "diff", "patch" to "diff",
        "gradle" to "kotlin", "vue" to "html", "svelte" to "html",
    )

    private val languagesByName = mapOf(
        "makefile" to "makefile", "gnumakefile" to "makefile", "justfile" to "makefile",
        "dockerfile" to "dockerfile", "containerfile" to "dockerfile",
        "cmakelists.txt" to "cmake",
        "cargo.lock" to "toml", "poetry.lock" to "toml",
        "gemfile" to "ruby", "rakefile" to "ruby",
        ".gitignore" to "ini", ".gitattributes" to "ini", ".dockerignore" to "ini",
        ".editorconfig" to "ini", ".npmrc" to "ini",
        "license" to "txt", "licence" to "txt", "changelog" to "txt",
        "authors" to "txt", "readme" to "txt", "todo" to "txt",
    )

    private val languagesByContentType = mapOf(
        "text/markdown" to "markdown", "text/x-markdown" to "markdown",
        "text/html" to "html", "application/xhtml+xml" to "html", "text/css" to "css", "text/csv" to "csv",
        "application/json" to "json", "application/xml" to "xml", "text/xml" to "xml",
        "application/yaml" to "yaml", "application/x-yaml" to "yaml", "text/yaml" to "yaml", "text/x-yaml" to "yaml",
        "application/toml" to "toml", "application/javascript" to "js", "text/javascript" to "js",
        "application/x-sh" to "sh", "application/sql" to "sql",
    )

    private val mimeTypes = mapOf(
        "md" to "text/markdown", "markdown" to "text/markdown",
        "csv" to "text/csv", "tsv" to "text/tab-separated-values",
        "html" to "text/html", "htm" to "text/html", "css" to "text/css", "js" to "text/javascript",
        "json" to "application/json", "xml" to "text/xml", "yaml" to "text/yaml", "yml" to "text/yaml",
        "toml" to "application/toml", "rs" to "text/rust", "kt" to "text/x-kotlin", "kts" to "text/x-kotlin",
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
        "webp" to "image/webp", "bmp" to "image/bmp", "ico" to "image/x-icon", "heic" to "image/heic",
        "heif" to "image/heif", "avif" to "image/avif", "tif" to "image/tiff", "tiff" to "image/tiff",
        "svg" to "image/svg+xml",
        "mp3" to "audio/mpeg", "wav" to "audio/x-wav", "ogg" to "audio/ogg", "flac" to "audio/flac",
        "m4a" to "audio/mp4", "mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm",
        "mov" to "video/quicktime", "avi" to "video/x-msvideo",
        "pdf" to "application/pdf", "epub" to "application/epub+zip", "rtf" to "application/rtf",
        "zip" to "application/zip", "tar" to "application/x-tar", "gz" to "application/gzip",
        "tgz" to "application/gzip", "bz2" to "application/x-bzip2", "xz" to "application/x-xz",
        "7z" to "application/x-7z-compressed", "rar" to "application/vnd.rar",
        "apk" to "application/vnd.android.package-archive", "jar" to "application/java-archive",
        "doc" to "application/msword", "xls" to "application/vnd.ms-excel", "ppt" to "application/vnd.ms-powerpoint",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt" to "application/vnd.oasis.opendocument.text",
        "ods" to "application/vnd.oasis.opendocument.spreadsheet",
        "odp" to "application/vnd.oasis.opendocument.presentation",
    )

    fun viewerKind(fileName: String, contentType: String? = null): ViewerKind {
        val extension = extensionOf(fileName)
        return when {
            extension in markdownExtensions -> ViewerKind.MARKDOWN
            extension in imageExtensions -> ViewerKind.IMAGE
            extension == "pdf" -> ViewerKind.PDF
            extension in mediaExtensions -> ViewerKind.MEDIA
            languageFromName(fileName) != null -> ViewerKind.TEXT
            else -> viewerKindFromType(baseType(contentType))
        }
    }

    /** The language for syntax highlighting, or `txt`. */
    fun language(fileName: String, contentType: String? = null): String =
        languageFromName(fileName) ?: languageFromType(baseType(contentType)) ?: "txt"

    /** The MIME type for opening or sharing a file. */
    fun mimeType(fileName: String, contentType: String? = null): String =
        mimeTypes[extensionOf(fileName)]
            ?: "text/plain".takeIf { languageFromName(fileName) != null }
            ?: baseType(contentType).ifEmpty { UNKNOWN_MIME_TYPE }

    /** A size such as `1.5 MiB`, or `--` if it is unknown (negative). */
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "--"
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes / 1024.0
        var unit = 0
        // From 1023.5 on, the number would be rounded to 1024.
        while (value >= 1023.5 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.US, if (value >= 100) "%.0f %s" else "%.1f %s", value, units[unit])
    }

    /** A speed such as `1.5 MiB/s`, or nothing if no bytes are moving. */
    fun formatRate(bytesPerSecond: Long): String =
        if (bytesPerSecond <= 0) "" else "${formatBytes(bytesPerSecond)}/s"

    private fun extensionOf(fileName: String) = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun languageFromName(fileName: String): String? {
        val name = fileName.lowercase(Locale.ROOT)
        val extension = extensionOf(fileName)
        return languagesByName[name]
            ?: "ini".takeIf { name.startsWith(".env") }
            ?: "markdown".takeIf { extension in markdownExtensions }
            ?: languagesByExtension[extension]
    }

    /** The type without parameters such as `charset`, or an empty string. */
    private fun baseType(contentType: String?): String =
        contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)

    private fun viewerKindFromType(type: String): ViewerKind {
        // Checked first, because image/svg+xml is shown as text, like .svg files.
        val language = languageFromType(type)
        return when {
            language == "markdown" -> ViewerKind.MARKDOWN
            language != null -> ViewerKind.TEXT
            type == "application/pdf" -> ViewerKind.PDF
            type.startsWith("image/") -> ViewerKind.IMAGE
            type.startsWith("audio/") || type.startsWith("video/") -> ViewerKind.MEDIA
            else -> ViewerKind.OTHER
        }
    }

    private fun languageFromType(type: String): String? = languagesByContentType[type] ?: when {
        type.endsWith("+json") -> "json"
        type.endsWith("+xml") -> "xml"
        type.endsWith("+yaml") -> "yaml"
        type.startsWith("text/") -> "txt"
        else -> null
    }
}
