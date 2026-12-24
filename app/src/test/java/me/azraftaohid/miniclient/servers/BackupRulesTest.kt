package me.azraftaohid.miniclient.servers

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import me.azraftaohid.miniclient.storage.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/** Backups contain only the server list and settings (`INV-9`). */
class BackupRulesTest {

    /** What the stores really use, in Android's `file` domain, which is `filesDir`. */
    private val expected = listOf("include file ${ServerStore.PATH}", "include file ${SettingsStore.PATH}")

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun Element.childElements(): List<Element> =
        List(childNodes.length) { childNodes.item(it) }.filterIsInstance<Element>()

    /** Every rule in this element, also excludes and rules for other domains. */
    private fun Element.rules(): List<String> =
        childElements().map { "${it.tagName} ${it.getAttribute("domain")} ${it.getAttribute("path")}" }

    @Test
    fun `the rules for Android 10 and 11 list only the servers and settings`() {
        val root = parse("src/main/res/xml/backup_rules.xml")
        assertEquals("full-backup-content", root.tagName)
        assertEquals(expected, root.rules())
    }

    @Test
    fun `the rules for Android 12 list the same for the cloud and for a new phone`() {
        val root = parse("src/main/res/xml/data_extraction_rules.xml")
        assertEquals("data-extraction-rules", root.tagName)
        // A missing section would mean that everything is copied.
        assertEquals(listOf("cloud-backup", "device-transfer"), root.childElements().map { it.tagName })
        root.childElements().forEach { assertEquals(it.tagName, expected, it.rules()) }
    }

    @Test
    fun `the manifest uses both files`() {
        val application = parse("src/main/AndroidManifest.xml").childElements().single { it.tagName == "application" }
        assertEquals("@xml/backup_rules", application.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
    }

    @Test
    fun `passwords are in none of the rules`() {
        for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            assertEquals(false, PasswordStore.PATH in File("src/main/res/xml/$name").readText())
        }
    }
}
