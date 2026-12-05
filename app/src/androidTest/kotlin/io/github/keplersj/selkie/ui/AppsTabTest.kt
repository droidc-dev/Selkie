package io.github.keplersj.selkie.ui

import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.mutableStateOf
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.AppList
import org.junit.Rule
import org.junit.Test

class AppsTabTest {
    @get:Rule val rule = createComposeRule()

    @Test fun unavailableAppsAreOnlyShownOnRequestWithTheirReason() {
        val apps = AppList(apps = listOf(
            AppEntry("ready.desktop", "Ready", argv = listOf("ready")),
            AppEntry("missing.desktop", "Missing", argv = listOf("missing"),
                available = false, unavailableReason = "exec-not-found"),
        ))
        rule.setContent {
            AppsTab("box", apps, null, installed = true, onOpen = { null }, onOpenDesktop = {})
        }
        rule.onNodeWithText("Ready").assertIsDisplayed()
        rule.onNodeWithText("Missing").assertDoesNotExist()
        rule.onNodeWithText("Show apps that cannot start (1)").performClick()
        rule.onNodeWithText("Missing").assertIsDisplayed()
        rule.onNodeWithText("The program in Exec was not found.").assertIsDisplayed()
        rule.onNodeWithText("Hide apps that cannot start").performClick()
        rule.onNodeWithText("Missing").assertDoesNotExist()
    }

    @Test fun televisionCanShowUnavailableReasons() {
        rule.setContent {
            TvUnavailableApps(listOf(AppEntry("missing.desktop", "Missing", available = false,
                unavailableReason = "flatpak-not-installed")))
        }
        rule.onNodeWithText("Missing").assertDoesNotExist()
        rule.onNodeWithText("Show apps that cannot start (1)").performClick()
        rule.onNodeWithText("Missing").assertIsDisplayed()
        rule.onNodeWithText("The Flatpak app is not installed.").assertIsDisplayed()
    }

    @Test fun categoryFilterCanBeClearedAfterItsAppsBecomeUnavailable() {
        val utility = AppEntry("utility.desktop", "Utility app", categories = listOf("Utility"),
            comment = "A utility", argv = listOf("utility"))
        val other = AppEntry("other.desktop", "Other app", argv = listOf("other"))
        val apps = mutableStateOf(AppList(apps = listOf(utility, other)))
        rule.setContent {
            AppsTab("box", apps.value, null, installed = true, onOpen = { null }, onOpenDesktop = {})
        }
        rule.onNodeWithText("Utilities").performClick()
        rule.onNodeWithText("Other app").assertDoesNotExist()
        rule.runOnIdle { apps.value = AppList(apps = listOf(utility.copy(available = false), other)) }
        rule.onNodeWithText("All").performClick()
        rule.onNodeWithText("Other app").assertIsDisplayed()
    }
}
