package me.azraftaohid.miniclient.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchitectureTest {

    @Test
    fun `the app follows the dependency rules`() {
        // Gradle runs unit tests in the module's folder.
        val sourceRoot = File("src/main/java")
        assertTrue("No source folder at ${sourceRoot.absolutePath}", sourceRoot.isDirectory)

        val root = sourceRoot.resolve("me/azraftaohid/miniclient")
        val files = sourceRoot.walkTopDown().filter { it.extension == "kt" }.toList()
        assertEquals("Files outside the root package", emptyList<File>(), files.filterNot { it.startsWith(root) })
        val sources = files.associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }

        val violations = ArchitectureRules.violations(sources)
        assertTrue(violations.joinToString("\n", "Architecture violations:\n"), violations.isEmpty())
    }

    // The tests below check the rules themselves.

    @Test
    fun `core uses only the standard library and serialization`() {
        allows("core/A.kt", "java.util.UUID", "kotlin.math.max", "kotlinx.serialization.Serializable")
        forbids(
            "core/A.kt", "okhttp3.HttpUrl", "android.net.Uri", "androidx.core.net.toUri", "org.json.JSONObject",
            "kotlinx.coroutines.Job", "$ROOT.protocol.MiniserveApi", "$ROOT.storage.SettingsStore",
        )
    }

    @Test
    fun `protocol uses OkHttp but not Android`() {
        allows(
            "protocol/A.kt", "$ROOT.core.RemotePath", "okhttp3.OkHttpClient", "okio.Buffer", "org.jsoup.Jsoup",
            "javax.net.ssl.SSLContext", "kotlinx.coroutines.Job",
        )
        forbids("protocol/A.kt", "android.net.Uri", "androidx.annotation.Keep", "$ROOT.servers.ServerProfile")
    }

    @Test
    fun `storage uses Android and DataStore`() {
        allows("storage/A.kt", "$ROOT.core.RemotePath", "android.content.Context", "androidx.datastore.core.DataStore")
        forbids("storage/A.kt", "okhttp3.Call", "okio.Buffer", "org.jsoup.Jsoup", "$ROOT.protocol.MiniserveApi")
    }

    @Test
    fun `servers uses protocol only in ServerConnector or to describe access`() {
        allows(
            "servers/ServerStore.kt", "$ROOT.core.ServerAddress", "$ROOT.storage.JsonStore",
            "$ROOT.protocol.ServerAccess", "$ROOT.protocol.ApprovedCertificate", "$ROOT.protocol.CertificateAuthority",
        )
        forbids(
            "servers/ServerStore.kt", "$ROOT.protocol.MiniserveApi", "$ROOT.protocol.*", "android.content.Context",
            "okhttp3.HttpUrl", "$ROOT.files.RemoteFiles",
        )
        allows("servers/ServerConnector.kt", "$ROOT.protocol.MiniserveApi")
    }

    @Test
    fun `files uses protocol but not Android`() {
        allows("files/A.kt", "$ROOT.core.RemotePath", "$ROOT.protocol.MiniserveApi", "$ROOT.servers.ServerStore")
        forbids("files/A.kt", "android.net.Uri", "okhttp3.Call", "$ROOT.storage.JsonStore", "$ROOT.editing.DraftStore")
    }

    @Test
    fun `editing reaches the server only through files`() {
        allows(
            "editing/A.kt", "$ROOT.core.TextDocument", "$ROOT.servers.ServerStore", "$ROOT.files.RemoteFiles",
            "$ROOT.storage.JsonStore",
        )
        forbids(
            "editing/A.kt", "$ROOT.protocol.MiniserveApi", "$ROOT.transfers.TransferEngine", "$ROOT.ui.theme.Theme",
            "android.content.Context", "okhttp3.Call",
        )
    }

    @Test
    fun `transfers uses protocol and Android`() {
        allows(
            "transfers/A.kt", "$ROOT.core.RemotePath", "$ROOT.protocol.UploadBody", "$ROOT.servers.ServerStore",
            "$ROOT.files.RemoteFiles", "$ROOT.storage.DownloadsFolder", "android.app.Service",
            "androidx.core.app.NotificationCompat",
        )
        forbids(
            "transfers/A.kt", "$ROOT.editing.DraftStore", "$ROOT.ui.AppNavigation", "okhttp3.Call",
            "androidx.compose.runtime.Composable",
        )
    }

    @Test
    fun `ui never reaches the server directly`() {
        allows(
            "ui/browse/A.kt", "$ROOT.core.RemotePath", "$ROOT.servers.ServerStore", "$ROOT.files.RemoteFiles",
            "$ROOT.editing.DraftStore", "$ROOT.transfers.TransferEngine", "$ROOT.ui.common.ErrorView",
            "android.content.Context", "androidx.compose.runtime.Composable", "androidx.lifecycle.ViewModel",
            "androidx.media3.exoplayer.ExoPlayer",
        )
        forbids(
            "ui/browse/A.kt", "$ROOT.protocol.MiniserveApi", "okhttp3.Call", "org.jsoup.Jsoup",
            "androidx.datastore.core.DataStore", "coil.ImageLoader",
        )
    }

    @Test
    fun `ui uses only the settings from storage`() {
        val settings = "storage/SettingsStore.kt" to
            "package $ROOT.storage\n\ndata class Settings(val wrap: Boolean)\n\nclass SettingsStore"
        fun violations(name: String) =
            ArchitectureRules.violations(mapOf(settings, file("ui/settings/A.kt", "import $ROOT.storage.$name")))

        assertEquals(emptyList<String>(), violations("SettingsStore") + violations("Settings"))
        assertEquals(1, violations("JsonStore").size)
        assertEquals(1, violations("*").size)
    }

    @Test
    fun `only three files import the root package`() {
        for (path in listOf(
            "ui/AppNavigation.kt", "transfers/TransferService.kt", "transfers/TransferRecoveryJob.kt",
        )) {
            allows(path, "$ROOT.AppGraph", "$ROOT.MiniClientApp")
        }
        forbids("ui/browse/AppNavigation.kt", "$ROOT.AppGraph")
        forbids("transfers/TransferEngine.kt", "$ROOT.AppGraph", "$ROOT.*")
        allows("ui/theme/Type.kt", "$ROOT.R", "$ROOT.R.font.inter", "$ROOT.BuildConfig")
    }

    @Test
    fun `the root package may use everything`() {
        allows("AppGraph.kt", "$ROOT.protocol.HttpClients", "okhttp3.OkHttpClient", "androidx.media3.datasource.DataSource")
    }

    @Test
    fun `logging and saved state are forbidden everywhere`() {
        for (path in listOf("AppGraph.kt", "ui/browse/A.kt")) {
            assertEquals(1, violationsOf(path, "import android.util.Log").size)
            assertEquals(1, violationsOf(path, "import android.util.*\nfun f() = Log.d(\"\", \"\")").size)
            assertEquals(1, violationsOf(path, "fun f() { println(1) }").size)
            assertEquals(1, violationsOf(path, "fun f(e: Exception) = e.printStackTrace()").size)
            assertEquals(1, violationsOf(path, "import androidx.lifecycle.SavedStateHandle").size)
        }
    }

    @Test
    fun `qualified names need no import to be found`() {
        assertEquals(1, violationsOf("core/A.kt", "val x: okhttp3.HttpUrl? = null").size)
        assertEquals(1, violationsOf("ui/browse/A.kt", "val x = $ROOT.protocol.HttpClients()").size)
        assertEquals(1, violationsOf("ui/browse/A.kt", "val x = $ROOT.AppGraph()").size)
        assertEquals(1, violationsOf("core/A.kt", "import java.util.UUID; import okhttp3.Call").size)
    }

    @Test
    fun `comments and strings are ignored`() {
        val code = """
            // import okhttp3.Call and println
            /* android.util.Log
            import okhttp3.Call */
            val url = "https://example.org" // "
            val quote = '"'
            val text = "\" println okhttp3.Call"
        """.trimIndent()
        assertEquals(emptyList<String>(), violationsOf("core/A.kt", code))
        assertEquals(1, violationsOf("core/A.kt", "$code\nval call: okhttp3.Call? = null").size)
    }

    @Test
    fun `every file is in a listed package that matches its folder`() {
        assertEquals(1, violationsOf("util/A.kt", "").size)
        assertEquals(1, ArchitectureRules.violations(mapOf("core/A.kt" to "package $ROOT.ui")).size)
    }

    private fun allows(path: String, vararg imports: String) = imports.forEach {
        assertEquals(emptyList<String>(), violationsOf(path, "import $it"))
    }

    private fun forbids(path: String, vararg imports: String) = imports.forEach {
        assertEquals("$path importing $it", 1, violationsOf(path, "import $it").size)
    }

    private fun violationsOf(path: String, code: String) = ArchitectureRules.violations(mapOf(file(path, code)))

    private fun file(path: String, code: String): Pair<String, String> {
        val folder = path.substringBeforeLast('/', "").replace('/', '.')
        return path to "package $ROOT${if (folder.isEmpty()) "" else ".$folder"}\n\n$code\n"
    }

    private companion object {
        const val ROOT = "me.azraftaohid.miniclient"
    }
}
