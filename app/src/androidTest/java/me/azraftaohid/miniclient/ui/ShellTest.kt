package me.azraftaohid.miniclient.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.ThemeMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShellTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private lateinit var original: Settings

    @Before
    fun useDefaultSettings() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
    }

    @After
    fun restoreSettings() = runBlocking { app.graph.settings.update { original } }

    private fun waitFor(tag: String) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForSelected(tag: String) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openTab(tag: String) {
        waitFor(tag)
        compose.onNodeWithTag(tag).performClick()
        waitForSelected(tag)
    }

    private fun scrollTo(tag: String) {
        waitFor("settings_list")
        compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag(tag))
    }

    private fun savedSettings(): Settings =
        Json.decodeFromString(app.filesDir.resolve(SettingsStore.PATH).readText())

    private fun waitForSaved(expected: Settings) {
        compose.waitUntil(TIMEOUT) { savedSettings() == expected }
        assertEquals(expected, savedSettings())
    }

    @Test
    fun startsWithTheServersAndSwitchesTabs() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("nav_servers")
            compose.onNodeWithTag("nav_servers").assertIsSelected()
            for (tab in listOf("nav_browse", "nav_transfers", "nav_settings", "nav_servers")) openTab(tab)
        }
    }

    @Test
    fun rotationKeepsTheTabTheSettingsAndTheGraph() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openTab("nav_settings")
            scrollTo("theme_dark")
            compose.onNodeWithTag("theme_dark").performClick()
            waitForSelected("theme_dark")
            waitForSaved(Settings(theme = ThemeMode.DARK))

            val graph = app.graph
            var before: MainActivity? = null
            scenario.onActivity {
                before = it
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            compose.waitUntil(TIMEOUT) {
                var isLandscape = false
                scenario.onActivity {
                    isLandscape = it !== before &&
                        it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                }
                isLandscape
            }

            waitFor("nav_rail")
            compose.onNodeWithTag("nav_settings").assertIsSelected()
            scrollTo("theme_dark")
            compose.onNodeWithTag("theme_dark").assertIsDisplayed().assertIsSelected()
            scenario.onActivity {
                assertNotSame(before, it)
                assertSame(graph, (it.application as MiniClientApp).graph)
            }

            // DataStore refuses a second store for the same file, so this also fails if the new activity made its own.
            scrollTo("word_wrap")
            compose.onNodeWithTag("word_wrap").assertIsOff().performClick()
            waitForSaved(Settings(theme = ThemeMode.DARK, wordWrap = true))
        }
    }

    @Test
    fun theTabAndTheSettingsReturnAfterARestart() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MiniClientUi(app.graph) }
        openTab("nav_settings")
        scrollTo("line_numbers")
        compose.onNodeWithTag("line_numbers").assertIsOn().performClick()
        waitForSaved(Settings(lineNumbers = false))

        restoration.emulateSavedInstanceStateRestore()

        waitForSelected("nav_settings")
        scrollTo("line_numbers")
        compose.onNodeWithTag("line_numbers").assertIsOff()
    }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
