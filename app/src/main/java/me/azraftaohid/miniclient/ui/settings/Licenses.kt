package me.azraftaohid.miniclient.ui.settings

import java.io.InputStream

/** A license whose full text is a [file] in the folder `licenses` of the assets. */
internal enum class License(val label: String, val file: String) {
    APACHE("Apache License 2.0", "apache-2.0.txt"),
    BOOST("Boost Software License 1.0", "bsl-1.0.txt"),
    /** With the copyright line, as in the library itself. */
    JSOUP("MIT License", "jsoup.txt"),
    /** With the copyright line, as in the miniserve repository. */
    MINISERVE("MIT License", "miniserve.txt"),
    MOZILLA("Mozilla Public License 2.0", "mpl-2.0.txt"),
    OPEN_FONT("SIL Open Font License 1.1", "ofl-1.1.txt"),
    /** With the copyright line, as in the Kotlin repository. */
    THREETEN("BSD 3-Clause License", "threetenbp.txt"),
    UNICODE("Unicode License v3", "unicode-3.0.txt"),
}

/**
 * A library, font or other work that is part of the app.
 *
 * @property copyright what its authors write in their license, readme or source files. Years are left out if every
 *   file has its own. Null if the authors write nothing.
 * @property version null if no test would notice that it is out of date
 * @property modules how the names of its libraries in the version catalog start
 */
internal class Component(
    val name: String,
    val license: License,
    val copyright: String?,
    val version: String? = null,
    val note: String? = null,
    val modules: List<String> = emptyList(),
)

/**
 * The libraries of a release build, also those that other libraries bring along, and what is copied into them.
 * `LicenseListTest` fails if a library or a version changes in the version catalog, but not here. The license and the
 * copyright line can change with the version.
 */
internal val LIBRARIES = listOf(
    Component(
        "AndroidX", License.APACHE, "Copyright The Android Open Source Project",
        note = "Activity, Core, DataStore, Lifecycle, Navigation and all smaller AndroidX libraries.",
        modules = listOf(
            "androidx.activity:", "androidx.core:", "androidx.datastore:", "androidx.lifecycle:", "androidx.navigation:",
        ),
    ),
    Component(
        "AndroidX Media3", License.APACHE,
        "Copyright The Android Open Source Project\nCopyright (C) 2010 Bill Cox, Sonic Library",
        version = "1.11.2",
        modules = listOf("androidx.media3:"),
    ),
    Component(
        "Boost special math functions", License.BOOST, "Copyright Eric Ford & Hubert Holin 2001.",
        note = "Part of the Kotlin standard library.",
    ),
    Component("Guava", License.APACHE, "Copyright The Guava Authors"),
    Component("JetBrains Java Annotations", License.APACHE, "Copyright 2000-2021 JetBrains s.r.o."),
    Component(
        "Jetpack Compose and Material icons", License.APACHE, "Copyright The Android Open Source Project",
        note = "Contains kotlinx.collections.immutable (Copyright 2016-2019 JetBrains s.r.o.) and code adapted from " +
            "fast_float and fast_double_parser.",
        modules = listOf("androidx.compose"),
    ),
    Component(
        "jsoup", License.JSOUP, "Copyright (c) 2009-2026 Jonathan Hedley <https://jsoup.org/>",
        version = "1.24.1",
        modules = listOf("org.jsoup:"),
    ),
    Component("JSpecify", License.APACHE, "Copyright The JSpecify Authors"),
    Component(
        "Kotlin standard library", License.APACHE,
        "Copyright 2010-2024 JetBrains s.r.o and respective authors and developers",
        version = "2.4.21",
        note = "Contains code from GWT (Copyright 2007 Google Inc.) and Guava (Copyright 2011 The Guava Authors).",
        modules = listOf("org.jetbrains.kotlin:"),
    ),
    Component(
        "kotlinx.coroutines", License.APACHE, "Copyright 2016-2025 JetBrains s.r.o and contributors",
        version = "1.11.0",
        modules = listOf("org.jetbrains.kotlinx:kotlinx-coroutines-"),
    ),
    Component(
        "kotlinx.serialization", License.APACHE,
        "Copyright 2017-2019 JetBrains s.r.o and respective authors and developers",
        version = "1.13.0",
        modules = listOf("org.jetbrains.kotlinx:kotlinx-serialization-"),
    ),
    Component(
        "miniserve", License.MINISERVE, "Copyright (c) 2018 Sven-Hendrik Haase",
        note = "The dark colors, and the styles of Markdown documents, are based on its web pages.",
    ),
    Component(
        "OkHttp", License.APACHE, "Copyright 2019 Square, Inc.",
        version = "5.5.1",
        note = "Contains code by Block, Inc., Twitter, Inc. and The Android Open Source Project.",
        modules = listOf("com.squareup.okhttp3:"),
    ),
    Component("Okio", License.APACHE, "Copyright 2013 Square, Inc."),
    // The Mozilla license requires telling where the source is.
    Component(
        "Public Suffix List", License.MOZILLA, copyright = null,
        note = "Part of OkHttp, in a compiled form. The source is at https://publicsuffix.org/list/public_suffix_list.dat",
    ),
    Component(
        "ThreeTen Backport", License.THREETEN,
        "Copyright (c) 2007-present, Stephen Colebourne & Michael Nascimento Santos.",
        note = "Part of the Kotlin standard library.",
    ),
    Component("Unicode IDNA mapping table", License.UNICODE, "© 2023 Unicode®, Inc.", note = "Part of OkHttp."),
)

/** The copyright lines are in the font files, and `LicenseListTest` compares them. */
internal val FONTS = listOf(
    Component(
        "Inter", License.OPEN_FONT, "Copyright 2016 The Inter Project Authors (https://github.com/rsms/inter)",
        version = "4.001",
    ),
    Component(
        "JetBrains Mono", License.OPEN_FONT,
        "Copyright 2020 The JetBrains Mono Project Authors (https://github.com/JetBrains/JetBrainsMono)",
        version = "2.211",
    ),
    Component(
        "KaTeX fonts", License.OPEN_FONT,
        "Copyright (c) 2009-2010, Design Science, Inc. (<www.mathjax.org>)\n" +
            "Copyright (c) 2014-2018 Khan Academy (<www.khanacademy.org>),\n" +
            "with Reserved Font Name KaTeX_AMS, KaTeX_Caligraphic, KaTeX_Fraktur, KaTeX_Main, KaTeX_Math, " +
            "KaTeX_SansSerif, KaTeX_Script, KaTeX_Size1, KaTeX_Size2, KaTeX_Size3, KaTeX_Size4, KaTeX_Typewriter.",
        note = "For the formulas in Markdown documents.",
    ),
    Component(
        "Space Grotesk", License.OPEN_FONT,
        "Copyright 2020 The Space Grotesk Project Authors (https://github.com/floriankarsten/space-grotesk)",
        version = "2.000",
    ),
)

/**
 * What the page shows about a [Component] or a Markdown script.
 *
 * @property license the name of the license
 * @property paragraphs its full text
 */
internal class LicenseEntry(
    val name: String,
    val version: String?,
    val copyright: String?,
    val note: String?,
    val license: String,
    val paragraphs: List<String>,
)

internal class LicenseSection(val title: String, val entries: List<LicenseEntry>)

/** Reads every license in the app. [open] gets the path of a file in the assets. */
internal fun readLicenses(open: (path: String) -> InputStream): List<LicenseSection> {
    fun read(path: String) = open(path).use { it.readBytes().decodeToString() }
    val texts = License.entries.associateWith { paragraphsOf(read("licenses/${it.file}")) }
    fun entriesOf(components: List<Component>) = components.map {
        LicenseEntry(it.name, it.version, it.copyright, it.note, it.license.label, texts.getValue(it.license))
    }
    return listOf(
        LicenseSection("Libraries and other code", entriesOf(LIBRARIES)),
        LicenseSection("Scripts for Markdown documents", splitScripts(read("markdown/LICENSES.txt"))),
        LicenseSection("Fonts", entriesOf(FONTS)),
    )
}

/** Splits the file that `tools/markdown/build.js` writes, with the license of every script in `markdown.js`. */
internal fun splitScripts(text: String): List<LicenseEntry> {
    val starts = SCRIPT_START.findAll(text).toList()
    return starts.mapIndexed { index, start ->
        val (name, version) = start.destructured
        val license = text.substring(start.range.last + 1, starts.getOrNull(index + 1)?.range?.first ?: text.length)
        val copyright = license.lineSequence().filter { it.startsWith("Copyright ") }.joinToString("\n")
        LicenseEntry(name, version, copyright.ifEmpty { null }, note = null, licenseName(license), paragraphsOf(license))
    }
}

/** A license can contain the same line of dashes, as the one of mdurl does. So a name and a version must follow. */
private val SCRIPT_START = Regex("""(?:^|\n-{80}\n\n)(\S+) (\d+\.\d+\.\d+\S*)\n\n""")

/** Few of the scripts say it themselves. */
private fun licenseName(text: String): String = when {
    "Permission is hereby granted, free of charge, to any person" in text -> "MIT License"
    "Permission to use, copy, modify, and/or distribute this software" in text -> "ISC License"
    "Neither the name of" in text -> "BSD 3-Clause License"
    "Redistribution and use in source and binary forms" in text -> "BSD 2-Clause License"
    else -> UNKNOWN_LICENSE
}

internal const val UNKNOWN_LICENSE = "Other license"

/**
 * Splits a license into parts that are quick to draw. The files break their lines after about 75 characters, which is
 * too wide for a phone, so this joins them again. It leaves out drawn lines and frames, such as `-----`.
 */
internal fun paragraphsOf(text: String): List<String> {
    val paragraphs = mutableListOf<StringBuilder>()
    var previous = ""
    for (line in text.lineSequence().map(::withoutFrame)) {
        when {
            line.isEmpty() -> Unit
            previous.isEmpty() -> paragraphs += StringBuilder(line)
            // A much shorter line ends there on purpose, as a heading does.
            else -> paragraphs.last().append(if (previous.length < MIN_WRAPPED_LENGTH) '\n' else ' ').append(line)
        }
        previous = line
    }
    return paragraphs.map { it.toString() }
}

private fun withoutFrame(line: String): String {
    val text = line.trim()
    val content = if (text.startsWith('*') && text.endsWith('*')) text.trim('*', ' ') else text
    return if (content.all { it in "-=" }) "" else content
}

private const val MIN_WRAPPED_LENGTH = 50
