package io.github.keplersj.selkie.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ImagePickerTest {
    @get:Rule val rule = createComposeRule()

    @Test fun choosingAnotherTagKeepsTheImageSelectedAndChangesItsRef() {
        val harbor = ImageCatalog.tuned.first { it.name == "Harbor" }.copy(alternateTags = listOf("45-droidc"))
        val variants = listOf(harbor)
        val selection = mutableStateOf<ImageSelection>(ImageSelection.Tuned("Harbor"))
        rule.setContent {
            SelkieTheme(dynamicColor = false) {
                ImagePicker(selection.value, { selection.value = it }, "", {}, device = DeviceClass.Phone, variants = variants)
            }
        }
        rule.onNodeWithText("Tag: fedora-droidc").performClick()
        rule.onNodeWithText("45-droidc").performClick()
        rule.onNodeWithText("Tag: 45-droidc").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(ImageCatalog.Resolved("Harbor", "ghcr.io/pinniped-os/harbor:45-droidc", true),
                ImageCatalog.resolve(selection.value, "", variants))
        }
    }

    @Test fun aRestoredUnavailableTagNeedsAnExplicitReselect() {
        val harbor = ImageCatalog.tuned.first { it.name == "Harbor" }
        val variants = listOf(harbor)
        val unavailable = ImageSelection.Tuned("Harbor", "ghcr.io/pinniped-os/harbor:47-droidc")
        val selection = mutableStateOf<ImageSelection>(unavailable)
        rule.setContent {
            SelkieTheme(dynamicColor = false) {
                ImagePicker(selection.value, { selection.value = it }, "", {}, device = DeviceClass.Phone, variants = variants)
            }
        }
        rule.onNodeWithText("Harbor: 47-droidc is unavailable", substring = true).assertIsDisplayed()
        rule.runOnIdle { assertNull(ImageCatalog.resolve(selection.value, "", variants)) }

        rule.onNodeWithText("Harbor").performClick()
        rule.onNodeWithText("Harbor: 47-droidc is unavailable", substring = true).assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(harbor.ref, ImageCatalog.resolve(selection.value, "", variants)?.ref)
        }
    }
}
