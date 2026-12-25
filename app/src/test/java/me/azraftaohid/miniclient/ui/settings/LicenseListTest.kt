package me.azraftaohid.miniclient.ui.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page with the licenses must change together with the libraries, scripts and fonts (`S-27`). */
class LicenseListTest {

    // Gradle runs unit tests in the module's folder.
    private val assets = File("src/main/assets")
    private val build = File("build.gradle.kts").readText()
    private val catalog = File("../gradle/libs.versions.toml").readText()

    /** @property module the group and the name */
    private class Library(val module: String, val version: String?)

    private fun versionOf(name: String): String {
        val line = Regex("""(?m)^${Regex.escape(name)} = "([^"]+)"$""").find(catalog)
        return requireNotNull(line) { "No version $name" }.groupValues[1]
    }

    /** What the build file adds to a release build. Libraries that these bring along are not known here. */
    private fun runtimeLibraries(): List<Library> {
        val declared = Regex("""(?m)^\s*(?:implementation|api|runtimeOnly|releaseImplementation)\((.+)\)$""")
            .findAll(build)
            .map { it.groupValues[1].removeSurrounding("platform(", ")") }
            .map { name ->
                assertTrue("$name is not from the version catalog", name.startsWith("libs."))
                val alias = Regex.escape(name.removePrefix("libs.").replace('.', '-'))
                val pattern = """(?m)^$alias = \{ group = "([^"]+)", name = "([^"]+)"(?:, version\.ref = "([^"]+)")? \}$"""
                val (group, artifact, version) =
                    requireNotNull(Regex(pattern).find(catalog)) { "$name is not in the version catalog" }.destructured
                Library("$group:$artifact", version.takeIf { it.isNotEmpty() }?.let(::versionOf))
            }
            .toList()
        assertTrue("${declared.map { it.module }}", declared.any { it.module == "com.squareup.okhttp3:okhttp" })
        // The Kotlin plugin adds this one by itself.
        return declared + Library("org.jetbrains.kotlin:kotlin-stdlib", versionOf("kotlin"))
    }

    @Test
    fun `every library has an entry with its version`() {
        for (library in runtimeLibraries()) {
            val component = LIBRARIES.singleOrNull { it.modules.any(library.module::startsWith) }
            assertNotNull("${library.module} needs one entry in LIBRARIES", component)
            if (component?.version != null) {
                assertEquals(
                    "The license or copyright line of ${library.module} may have changed too",
                    library.version, component.version,
                )
            }
        }
    }

    @Test
    fun `every license has a file and a component`() {
        val files = assets.resolve("licenses").list().orEmpty().toSet()
        assertEquals(License.entries.map { it.file }.toSet(), files)
        assertEquals(License.entries.toSet(), (LIBRARIES + FONTS).map { it.license }.toSet())
    }

    @Test
    fun `the page has a name and a full license for everything`() {
        val sections = readLicenses { assets.resolve(it).inputStream() }
        assertEquals(3, sections.size)
        val entries = sections.flatMap { it.entries }
        assertEquals("Names appear twice", entries.size, entries.map { it.name }.toSet().size)
        for (section in sections) assertTrue(section.title, section.entries.isNotEmpty())
        for (entry in entries) assertTrue(entry.name, entry.paragraphs.sumOf { it.length } > 500)
    }

    @Test
    fun `the license of jsoup is the one in the library`() {
        val original = requireNotNull(javaClass.getResource("/META-INF/jsoup/LICENSE")).readText()
        assertEquals(original, assets.resolve("licenses/${License.JSOUP.file}").readText())
    }

    @Test
    fun `copyright lines match the license files that have one`() {
        for (license in listOf(License.JSOUP, License.MINISERVE, License.THREETEN)) {
            val copyright = requireNotNull(LIBRARIES.single { it.license == license }.copyright)
            assertTrue(copyright, copyright in assets.resolve("licenses/${license.file}").readText().lines())
        }
    }

    @Test
    fun `every font has an entry with its version and copyright line`() {
        val fonts = File("src/main/res/font").listFiles().orEmpty()
        assertTrue("No fonts", fonts.isNotEmpty())
        for (font in fonts) {
            // A font holds its names as UTF-16.
            val content = font.readBytes().toString(Charsets.ISO_8859_1)
            fun has(text: String) = text.toByteArray(Charsets.UTF_16BE).toString(Charsets.ISO_8859_1) in content
            val component = FONTS.find { it.version != null && has("Version ${it.version}") && has(it.copyright.orEmpty()) }
            assertNotNull("${font.name} needs an entry in FONTS", component)
        }
    }

    @Test
    fun `the entry for the KaTeX fonts names all of them`() {
        val names = assets.resolve("markdown/fonts").list().orEmpty().map { it.substringBefore('-') }.distinct().sorted()
        val copyright = FONTS.single { it.name == "KaTeX fonts" }.copyright.orEmpty()
        assertEquals("with Reserved Font Name ${names.joinToString()}.", copyright.lines().last())
    }

    @Test
    fun `every Markdown script has an entry`() {
        val scripts = splitScripts(assets.resolve("markdown/LICENSES.txt").readText())
        val licenses = scripts.associate { it.name to it.license }
        val expected = mapOf(
            "highlight.js" to "BSD 3-Clause License",
            "katex" to "MIT License",
            "markdown-it" to "MIT License",
            "markdown-it-footnote" to "MIT License",
            "markdown-it-task-lists" to "ISC License",
            "markdown-it-texmath" to "MIT License",
        )
        assertEquals(expected, licenses.filterKeys { it in expected })
        for (script in scripts) {
            assertNotNull("${script.name} has no copyright line", script.copyright)
            assertTrue("The license of ${script.name} is not known", script.license != UNKNOWN_LICENSE)
        }
    }

    @Test
    fun `a line of dashes inside a license does not end it`() {
        val line = "\n${"-".repeat(80)}\n\n"
        val scripts = splitScripts(
            "one 1.0.0\n\nCopyright A\n${line}Parts are based on two:\n\nCopyright B\n${line}@a/b 2.0.0-rc.1\n\nCopyright C\n",
        )
        assertEquals(listOf("one", "@a/b"), scripts.map { it.name })
        assertEquals(listOf("1.0.0", "2.0.0-rc.1"), scripts.map { it.version })
        assertEquals(listOf("Copyright A\nCopyright B", "Copyright C"), scripts.map { it.copyright })
        assertEquals(listOf("Copyright A", "Parts are based on two:", "Copyright B"), scripts.first().paragraphs)
    }

    @Test
    fun `wrapped lines are joined and frames are left out`() {
        val text = """

            2. A heading
            ------------
              The first line of a paragraph that is as long as the file allows
              and its end.

            ********************************************************************
            *  Text in a frame that goes on until it reaches the right border  *
            *  and then a bit more.                                            *
            ********************************************************************
            * A list item
        """.trimIndent()
        assertEquals(
            listOf(
                "2. A heading",
                "The first line of a paragraph that is as long as the file allows and its end.",
                "Text in a frame that goes on until it reaches the right border and then a bit more.",
                "* A list item",
            ),
            paragraphsOf(text),
        )
    }

    @Test
    fun `no word of a license is lost`() {
        val words = Regex("""\w+""")
        val files = assets.resolve("licenses").listFiles().orEmpty().toList() + assets.resolve("markdown/LICENSES.txt")
        for (file in files) {
            val text = file.readText()
            val shown = paragraphsOf(text).joinToString("\n")
            assertEquals(file.name, words.findAll(text).map { it.value }.toList(), words.findAll(shown).map { it.value }.toList())
        }
    }
}
