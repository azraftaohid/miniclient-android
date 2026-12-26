package me.azraftaohid.miniclient.ui.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.storage.Settings
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The page with the open source licenses, in the real app. */
@RunWith(AndroidJUnit4::class)
class LicensesTest {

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

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openTab(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
        waitFor(hasTestTag(tag) and isSelected())
    }

    private fun openLicenses() {
        openTab("nav_settings")
        waitFor(hasTestTag("settings_list"))
        compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("open_licenses"))
        compose.onNodeWithTag("open_licenses").assertHeightIsAtLeast(48.dp).performClick()
        waitForLicenses()
    }

    private fun waitForLicenses() {
        waitFor(hasTestTag("licenses_list"))
        // Until the change of screens has ended.
        waitUntilGone(hasTestTag("settings_list"))
    }

    private fun waitForSettings() {
        waitFor(hasTestTag("settings_list"))
        waitUntilGone(hasTestTag("licenses_list"))
        compose.onNodeWithTag("nav_settings").assertIsSelected()
    }

    private fun waitUntilGone(matcher: SemanticsMatcher) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()
    }

    private fun scrollTo(matcher: SemanticsMatcher) =
        compose.onNodeWithTag("licenses_list").performScrollToNode(matcher)

    private fun hasState(state: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    @Test
    fun showsEverySectionAndTheTextOfALicense() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openLicenses()
            compose.onNodeWithTag("nav_settings").assertIsSelected()

            scrollTo(hasTestTag("license_OkHttp"))
            compose.onNodeWithTag("license_OkHttp").assertHeightIsAtLeast(48.dp).assert(hasState("Collapsed")).performClick()
            waitFor(hasTestTag("license_OkHttp") and hasState("Expanded"))
            scrollTo(hasText("END OF TERMS AND CONDITIONS"))

            scrollTo(hasTestTag("license_katex"))
            compose.onNodeWithTag("license_katex").performClick()
            scrollTo(hasText("Permission is hereby granted, free of charge", substring = true))

            scrollTo(hasTestTag("license_KaTeX fonts"))

            scrollTo(hasTestTag("license_OkHttp"))
            compose.onNodeWithTag("license_OkHttp").performClick()
            waitFor(hasTestTag("license_OkHttp") and hasState("Collapsed"))
        }
    }

    @Test
    fun backAndTheTabReturnToTheSettings() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openLicenses()
            compose.onNodeWithTag("licenses_back").performClick()
            waitForSettings()

            openLicenses()
            compose.onNodeWithTag("nav_settings").performClick()
            waitForSettings()
        }
    }

    @Test
    fun anotherTabKeepsThePageOpen() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openLicenses()
            openTab("nav_transfers")
            waitUntilGone(hasTestTag("licenses_list"))
            openTab("nav_settings")
            waitForLicenses()

            compose.onNodeWithTag("licenses_back").performClick()
            waitForSettings()
        }
    }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
