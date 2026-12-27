package me.azraftaohid.miniclient.architecture

/**
 * The dependency rules in Blueprint section 4.2 and `AGENTS.md` section 5.
 *
 * Imports are checked against what each package may use, so an unknown library is a violation too.
 * Fully qualified names in the code are checked in the same way, because they need no import.
 */
internal object ArchitectureRules {
    private const val ROOT = "me.azraftaohid.miniclient"
    private const val SETTINGS_FILE = "storage/SettingsStore.kt"

    private enum class Library(vararg val prefixes: String) {
        STANDARD("kotlin", "java", "javax"),
        SERIALIZATION("kotlinx.serialization"),
        COROUTINES("kotlinx.coroutines"),
        ANDROID("android", "androidx", "org.json"),
        DATASTORE("androidx.datastore"),
        COMPOSE("androidx.compose"),
        MEDIA3("androidx.media3"),
        OKHTTP("okhttp3"),
        OKIO("okio"),
        JSOUP("org.jsoup"),
    }

    private class Allowed(val packages: Set<String>, vararg libraries: Library) {
        val libraries = libraries.toSet() + Library.STANDARD + Library.SERIALIZATION
    }

    // "Android" in the blueprint covers all of androidx, except the libraries that it lists by name.
    private val allowed = mapOf(
        "core" to Allowed(emptySet()),
        "protocol" to Allowed(
            setOf("core"),
            Library.COROUTINES, Library.OKHTTP, Library.OKIO, Library.JSOUP,
        ),
        "storage" to Allowed(
            setOf("core"),
            Library.COROUTINES, Library.ANDROID, Library.DATASTORE,
        ),
        "servers" to Allowed(setOf("core", "protocol", "storage"), Library.COROUTINES),
        "files" to Allowed(setOf("core", "protocol", "servers"), Library.COROUTINES),
        "editing" to Allowed(setOf("core", "servers", "files", "storage"), Library.COROUTINES),
        "transfers" to Allowed(
            setOf("core", "protocol", "servers", "files", "storage"),
            Library.COROUTINES, Library.ANDROID,
        ),
        "ui" to Allowed(
            setOf("core", "servers", "files", "editing", "transfers", "storage"),
            Library.COROUTINES, Library.ANDROID, Library.COMPOSE, Library.MEDIA3,
        ),
    )

    private val mayImportRoot = setOf(
        "ui/AppNavigation.kt",
        "transfers/TransferService.kt",
        "transfers/TransferRecoveryJob.kt",
    )

    // Rule 3: `servers` builds a ServerAccess, with its approved certificate, for `HttpClients`, and stores
    // imported custom CA certificates (`CertificateAuthority`). Apart from that, only ServerConnector uses `protocol` (rule 4).
    private const val SERVER_CONNECTOR = "servers/ServerConnector.kt"
    private val protocolTypesForServers = setOf("ServerAccess", "ApprovedCertificate", "CertificateAuthority")

    private val forbiddenCode = mapOf(
        Regex("""\bLog\s*\.|\bandroid\.util\.Log\b""") to "Log",
        Regex("""\bprintln\b""") to "println",
        Regex("""\bprintStackTrace\b""") to "printStackTrace",
        Regex("""\b(?:SavedStateHandle|createSavedStateHandle)\b""") to "SavedStateHandle",
    )

    // One pass from left to right, so that a quote in a comment or a `//` in a string is not misread.
    private val commentsAndLiterals = Regex(
        "\"\"\".*?\"\"\"+" +
            "|\"(?:\\\\.|[^\"\\\\\\n])*+\"" +
            "|'(?:\\\\u[0-9a-fA-F]{4}|\\\\.|[^'\\\\\\n])'" +
            "|//[^\\n]*" +
            "|/\\*.*?\\*/",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val packageLine = Regex("""(?m)^\s*package\s+([\w.`]+)""")
    private val importLine = Regex("""(?m)(?:^|;)[ \t]*import[ \t]+([\w.`]+(?:\.\*)?)""")
    private val qualifiedName = Regex("""(?<![\w.])[a-z]\w*(?:\.\w+)+""")
    private val topLevelDeclaration =
        Regex("""(?m)^(?:[a-z]+ )*(?:class|interface|object|typealias|fun|val|var) (?:<[^>]*> )?(?:\w+\.)?(\w+)""")

    /**
     * Returns one message per violation.
     *
     * @param sources the text of every Kotlin file, by its path below the root package's folder
     */
    fun violations(sources: Map<String, String>): List<String> {
        val settingsTypes = sources[SETTINGS_FILE]
            ?.let { source -> topLevelDeclaration.findAll(withoutLiterals(source)).map { it.groupValues[1] }.toSet() }
            .orEmpty() + "SettingsStore"
        return sources.flatMap { (path, source) ->
            fileViolations(path, withoutLiterals(source), settingsTypes).distinct().map { "$path: $it" }
        }
    }

    private fun withoutLiterals(source: String) = commentsAndLiterals.replace(source) { match ->
        // Keeps the line breaks, because imports are found by line.
        if (match.value.startsWith("/")) match.value.filter { it == '\n' }.ifEmpty { " " } else "\"\""
    }

    private fun fileViolations(path: String, code: String, settingsTypes: Set<String>): List<String> = buildList {
        val folder = path.substringBeforeLast('/', "")
        val expectedPackage = if (folder.isEmpty()) ROOT else "$ROOT.${folder.replace('/', '.')}"
        val actualPackage = packageLine.find(code)?.groupValues?.get(1)?.replace("`", "")
        if (actualPackage != expectedPackage) add("is in package $actualPackage instead of $expectedPackage")

        forbiddenCode.forEach { (pattern, name) -> if (pattern.containsMatchIn(code)) add("must not use $name") }

        // The root package may use everything.
        if (folder.isEmpty()) return@buildList
        val from = folder.substringBefore('/')
        val rules = allowed[from]
        if (rules == null) {
            add("is in package $from, which Blueprint section 4.2 does not list")
            return@buildList
        }

        val imports = importLine.findAll(code).map { it.groupValues[1].replace("`", "") }
        imports.forEach { name -> check(path, from, rules, name, settingsTypes)?.let(::add) }

        val body = packageLine.replace(importLine.replace(code, ""), "")
        qualifiedName.findAll(body).map { it.value }
            // Any other chain, such as `list.size`, is not a package name.
            .filter { libraryOf(it) != null || isBelow(it, ROOT) }
            .forEach { name -> check(path, from, rules, name, settingsTypes)?.let(::add) }
    }

    private fun check(
        path: String,
        from: String,
        rules: Allowed,
        name: String,
        settingsTypes: Set<String>,
    ): String? {
        if (!isBelow(name, ROOT)) {
            val library = libraryOf(name)
            return if (library != null && library in rules.libraries) null else "$from must not use $name"
        }

        val segments = name.removePrefix(ROOT).removePrefix(".").split('.')
        val target = segments.first()
        val type = segments.getOrNull(1)
        val permitted = when {
            target == "R" || target == "BuildConfig" -> true
            target !in allowed -> path in mayImportRoot
            target == from -> true
            target !in rules.packages -> false
            from == "ui" && target == "storage" -> type in settingsTypes
            from == "servers" && target == "protocol" ->
                path == SERVER_CONNECTOR || type in protocolTypesForServers
            else -> true
        }
        return if (permitted) null else "must not use $name"
    }

    /** The library with the longest matching prefix, so that `androidx.compose` is not just Android. */
    private fun libraryOf(name: String): Library? = Library.entries
        .flatMap { library -> library.prefixes.filter { isBelow(name, it) }.map { it to library } }
        .maxByOrNull { (prefix, _) -> prefix.length }
        ?.second

    private fun isBelow(name: String, prefix: String) = name == prefix || name.startsWith("$prefix.")
}
