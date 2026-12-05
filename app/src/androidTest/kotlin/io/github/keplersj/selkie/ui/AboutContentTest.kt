package io.github.keplersj.selkie.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class AboutContentTest {
    @get:Rule val rule = createComposeRule()

    @Test fun displaysBuildAndBundledRevisionsAlongsideRuntimeVersion() {
        rule.setContent {
            AboutContent(
                version = "1.2.3", selkieCommit = "123abcd", droidcRef = "456efab",
                droidc = "runtime version", proot = "proot version", platform = "platform",
                onOpenSource = {}, onBack = {},
            )
        }
        rule.onNodeWithText("Selkie 1.2.3 (123abcd) (MIT license)").assertIsDisplayed()
        rule.onNodeWithText("Bundled droidc revision 456efab").assertIsDisplayed()
        rule.onNodeWithText("droidc: runtime version (bundled, host-link protocol unknown)").assertIsDisplayed()
    }

    @Test fun displaysKnownHostLinkProtocol() {
        rule.setContent {
            AboutContent(
                version = "1.2.3", selkieCommit = "123abcd", droidcRef = "456efab",
                droidc = "runtime version", proot = "proot version", platform = "platform",
                onOpenSource = {}, onBack = {}, protocol = 1, downloaded = true,
            )
        }
        rule.onNodeWithText("droidc: runtime version (downloaded, host-link protocol 1)").assertIsDisplayed()
    }
}
