// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Shots.PHONE, sdk = [35])
class SetupShots {
    @get:Rule val compose = createComposeRule()
    private val initial = SetupState(false, false, false, false, false, false)

    @Test fun welcome() {
        compose.shoot("setup_welcome") { SetupPage(Step.WELCOME, initial) {} }
        compose.onNodeWithText("English").assertIsDisplayed()
    }

    @Test fun consentBeforeSettings() {
        var action: SetupAction? = null
        compose.shoot("setup_disclosure") { SetupPage(Step.DISCLOSURE, initial) { action = it } }
        compose.onNodeWithText("Open settings").assertDoesNotExist()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(SetupAction.DECLINE, action)
    }

    @Test fun restoredStepStillNeedsConsent() {
        compose.shoot("setup_guard") { SetupPage(Step.ACCESSIBILITY, initial) {} }
        compose.onNodeWithText("Open settings").assertDoesNotExist()
        compose.onNodeWithText("Agree").assertExists()
    }

    @Config(qualifiers = "+ja")
    @Test fun restricted() {
        compose.shoot("setup_accessibility_ja") { SetupPage(Step.ACCESSIBILITY, initial.copy(agreed = true)) {} }
        compose.onNodeWithText("制限付き設定", substring = true).assertIsDisplayed()
    }

    @Test fun microphoneGranted() {
        compose.shoot("setup_mic") { SetupPage(Step.MICROPHONE, initial.copy(agreed = true, microphone = true)) {} }
        compose.onNodeWithText("Allow").assertDoesNotExist()
        compose.onNodeWithText("Next").assertIsDisplayed()
    }

    @Config(qualifiers = "+ja-night")
    @Test fun shortcut() = compose.shoot("setup_shortcut_ja") {
        SetupPage(Step.BUTTON, initial.copy(agreed = true)) {}
    }

    @Test fun blockedNotificationsHaveSettingsFallback() {
        var action: SetupAction? = null
        compose.shoot("setup_notifications") {
            SetupPage(Step.NOTIFICATIONS, initial.copy(agreed = true)) { action = it }
        }
        compose.onNodeWithText("Open App info").performClick()
        assertEquals(SetupAction.APP_INFO, action)
    }

    @Test fun windowsPairingWalkthrough() {
        compose.shoot("pair_options") { PairingScreen {} }
        compose.onNodeWithText("Muse Pair · Windows").performClick()
        compose.onNodeWithText("muse-pair-windows", substring = true).assertExists()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Enter your SDK token", substring = true).assertExists()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Scan QR code").assertIsDisplayed()
    }

    @Config(qualifiers = "+ja")
    @Test fun macPairingWalkthrough() {
        compose.shoot("pair_options_ja") { PairingScreen {} }
        compose.onNodeWithText("Muse Pair · Mac").performClick()
        compose.onNodeWithText("museearth.ai/download/muse-pair", substring = true).assertExists()
        compose.onNodeWithText("次へ").performClick()
        compose.onNodeWithText("次へ").performClick()
        compose.onNodeWithText("QR コードを読み取る").assertIsDisplayed()
    }

    @Test fun pairing() = compose.shoot("pairing") { PairingScreen {} }

    @Test fun noMacHelp() = checkHelp("SSH and ADB Advanced setup", "Revoke")

    @Config(qualifiers = "+ja")
    @Test fun noMacHelpJa() = checkHelp("SSH と ADB（上級者向け）", "解除")

    private fun checkHelp(label: String, cleanup: String) {
        compose.shoot("pairing_" + cleanup) { PairingScreen {} }
        val help = compose.onNodeWithText(label)
        val details = compose.onNodeWithText(cleanup, substring = true)
        details.assertDoesNotExist()
        help.assertIsDisplayed().performClick()
        details.assertIsDisplayed()
        compose.onNode(androidx.compose.ui.test.hasText(cleanup, substring = true) and
            androidx.compose.ui.test.hasText("ADB", substring = true) and
            androidx.compose.ui.test.hasText("SSH", substring = true)).assertExists()
        help.performClick()
        details.assertDoesNotExist()
    }

    @Test fun skippedEssentials() {
        compose.shoot("setup_skipped") { SetupPage(Step.START, initial.copy(agreed = true)) {} }
        compose.onNodeWithText("Start").assertDoesNotExist()
    }
}
