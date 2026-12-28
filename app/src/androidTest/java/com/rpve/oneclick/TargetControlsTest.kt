package com.rpve.oneclick

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TargetControlsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun togglesAreIndependentAndExposeTheirEnabledState() {
        compose.setContent {
            var targets by remember {
                mutableStateOf(listOf(
                    TargetConfig(id = "hook", name = "Hook"),
                    TargetConfig(id = "dav", name = "DAV", type = DestinationType.WEBDAV),
                ))
            }
            MaterialTheme {
                TargetToggles(targets, enabled = true) { id, enabled ->
                    targets = targets.map { if (it.id == id) it.copy(enabled = enabled) else it }
                }
            }
        }
        val hook = compose.onNodeWithContentDescription("Hook, Webhook")
        val dav = compose.onNodeWithContentDescription("DAV, WebDAV")
        hook.assertIsOff()
        dav.assertIsOff()
        hook.performClick().assertIsOn()
        dav.assertIsOff()
        dav.performScrollTo().performClick().assertIsOn()
        hook.assertIsOn()
        compose.onNodeWithText("2 of 2 targets enabled").assertExists()
        hook.performScrollTo().performClick().assertIsOff()
        dav.assertIsOn()
    }

    @Test
    fun loadingOrSavingDisablesEnablementControls() {
        compose.setContent {
            MaterialTheme {
                TargetToggles(listOf(TargetConfig(name = "Hook")), enabled = false) { _, _ ->
                    fail("Disabled controls must not change targets")
                }
            }
        }
        compose.onNodeWithContentDescription("Hook, Webhook").assertIsNotEnabled()
    }

    @Test
    fun editorValidatesBeforeSaveAndUsesExplicitSave() {
        var saved: TargetConfig? = null
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                TargetEditor(
                    initial = TargetConfig(name = ""), enabled = true, canDelete = false,
                    onSave = { saved = it }, onDelete = {}, onCancel = {},
                )
                }
            }
        }
        compose.onNodeWithText("Save target").performScrollTo().performClick()
        compose.onNodeWithText("A destination name is required.").assertExists()
        compose.onNodeWithText("Target name").performTextInput("Hook")
        compose.onNodeWithText("Webhook URL (https://...)").performTextInput("https://example.test/upload")
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Save target").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("Hook", saved?.name)
            assertEquals("https://example.test/upload", saved?.url)
            assertEquals(false, saved?.enabled)
        }
    }

    @Test
    fun cancelDoesNotSaveDraftAndFtpWarningIsVisible() {
        var cancelled = false
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                TargetEditor(
                    initial = TargetConfig(name = "FTP", type = DestinationType.FTP),
                    enabled = true, canDelete = false,
                    onSave = { fail("Cancel must not save") }, onDelete = {},
                    onCancel = { cancelled = true },
                )
                }
            }
        }
        compose.onNodeWithText(
            "Standard FTP is unencrypted and can expose credentials and media. Prefer HTTPS WebDAV or a secure webhook.",
        ).assertExists()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(cancelled) }
    }
}
