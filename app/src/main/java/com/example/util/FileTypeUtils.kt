package com.example.util

import android.webkit.MimeTypeMap
import com.example.data.model.ViewerKind
import java.util.Locale

object FileTypeUtils {

    private val markdownExtensions = setOf("md", "markdown", "mdx")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "heic", "heif")
    private val pdfExtensions = setOf("pdf")
    private val mediaExtensions = setOf("mp3", "wav", "ogg", "flac", "m4a", "mp4", "mkv", "webm", "mov", "avi")

    private val codeExtensionMap = mapOf(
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
        "gradle" to "kotlin", "vue" to "html", "svelte" to "html"
    )

    private val specialTextFilenames = mapOf(
        "makefile" to "makefile",
        "gnumakefile" to "makefile",
        "justfile" to "makefile",
        "dockerfile" to "dockerfile",
        "containerfile" to "dockerfile",
        "cmakelists.txt" to "cmake",
        "cargo.lock" to "toml",
        "poetry.lock" to "toml",
        "gemfile" to "ruby",
        "rakefile" to "ruby",
        ".gitignore" to "ini",
        ".gitattributes" to "ini",
        ".dockerignore" to "ini",
        ".editorconfig" to "ini",
        ".npmrc" to "ini",
        "license" to "txt",
        "licence" to "txt",
        "changelog" to "txt",
        "authors" to "txt",
        "readme" to "txt",
        "todo" to "txt"
    )

    fun classifyFile(fileName: String, contentTypeHint: String? = null): ViewerKind {
        val clean = fileName.trimEnd('/')
        val lower = clean.lowercase(Locale.ROOT)
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)

        if (ext in markdownExtensions) return ViewerKind.MARKDOWN
        if (ext in imageExtensions) return ViewerKind.IMAGE
        if (ext in pdfExtensions) return ViewerKind.PDF
        if (ext in mediaExtensions) return ViewerKind.MEDIA
        if (lower in specialTextFilenames || lower.startsWith(".env")) return ViewerKind.CODE
        if (ext in codeExtensionMap) return ViewerKind.CODE

        if (contentTypeHint != null) {
            val ct = contentTypeHint.lowercase(Locale.ROOT)
            if (ct.startsWith("image/")) return ViewerKind.IMAGE
            if (ct.startsWith("application/pdf")) return ViewerKind.PDF
            if (ct.startsWith("audio/") || ct.startsWith("video/")) return ViewerKind.MEDIA
            if (ct.startsWith("text/") || ct.contains("json") || ct.contains("xml") || ct.contains("yaml")) {
                return ViewerKind.CODE
            }
        }
        return ViewerKind.BINARY
    }

    fun detectLanguage(fileName: String): String {
        val clean = fileName.trimEnd('/')
        val lower = clean.lowercase(Locale.ROOT)
        if (lower in specialTextFilenames) return specialTextFilenames.getValue(lower)
        if (lower.startsWith(".env")) return "ini"
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in markdownExtensions) return "markdown"
        return codeExtensionMap[ext] ?: "txt"
    }

    fun isEditableText(fileName: String, contentTypeHint: String? = null): Boolean {
        val kind = classifyFile(fileName, contentTypeHint)
        return kind == ViewerKind.MARKDOWN || kind == ViewerKind.CODE
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext == "md" || ext == "markdown") return "text/markdown"
        if (ext == "yaml" || ext == "yml") return "text/yaml"
        if (ext == "toml") return "application/toml"
        if (ext == "rs") return "text/rust"
        if (ext == "kt" || ext == "kts") return "text/x-kotlin"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "--"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unitIdx = -1
        while (value >= 1024.0 && unitIdx < units.lastIndex) {
            value /= 1024.0
            unitIdx++
        }
        return if (value >= 100) {
            String.format(Locale.US, "%.0f %s", value, units[unitIdx])
        } else {
            String.format(Locale.US, "%.1f %s", value, units[unitIdx])
        }
    }

    fun formatSpeed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0L) return ""
        return "${formatBytes(bytesPerSecond)}/s"
    }
}
