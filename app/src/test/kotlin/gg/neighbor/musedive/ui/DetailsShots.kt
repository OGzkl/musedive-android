// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import android.app.LocaleManager
import android.os.LocaleList
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Shots.PHONE)
class DetailsShots {
    @get:Rule val compose = createComposeRule()

    private val setup = SetupState(true, true, true, false, true, true)

    @Test fun details() {
        compose.shoot("details") { DetailsScreen(setup, {}, {}, {}) }
        compose.onNodeWithText("Language").assertIsDisplayed()
        compose.onNodeWithText("English").assertIsSelected()
        compose.onNodeWithText("日本語").performClick()
        compose.runOnIdle {
            assertEquals("ja", RuntimeEnvironment.getApplication().getSystemService(LocaleManager::class.java)
                .applicationLocales.toLanguageTags())
        }
    }

    @Test fun commandAndBlockListsOpenSeparately() {
        compose.setContent {
            gg.neighbor.musedive.ui.theme.MuseDiveTheme {
                DetailsScreen(setup, {}, {}, {})
            }
        }
        compose.onNodeWithText("No commands yet").assertDoesNotExist()
        compose.onNodeWithText("Last commands ·", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("No commands yet").assertIsDisplayed()
        compose.onNodeWithText("‹ Back").performClick()
        compose.onNodeWithText("Blocked apps ·", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Search apps or packages").assertIsDisplayed()
        compose.onNodeWithText("‹ Back").performClick()
        compose.onNodeWithText("Blocked apps ·", substring = true).assertIsDisplayed()
    }

    @Test fun incompleteSetupGuardsStartAndPairing() {
        var visits = 0
        compose.setContent {
            gg.neighbor.musedive.ui.theme.MuseDiveTheme {
                DetailsScreen(setup.copy(agreed = false), {}, { error("Unaccepted disclosure") }, { visits++ })
            }
        }
        compose.onNodeWithText("Link running").performClick()
        compose.onNodeWithText("Pair with Muse").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(2, visits) }
    }

    @Config(qualifiers = "+ja-night")
    @Test fun detailsJapanese() {
        compose.shoot("details_ja") { DetailsScreen(setup, {}, {}, {}) }
        compose.onNodeWithText("言語").assertIsDisplayed()
        compose.onNodeWithText("日本語").assertIsSelected()
    }

    @Config(qualifiers = "+ja")
    @Test fun chineseFirstLaunchThenRespectSystemChoice() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(LocaleManager::class.java)
        Language.wrap(app)
        assertEquals("zh", manager.applicationLocales.toLanguageTags())
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        Language.wrap(app)
        assertEquals("", manager.applicationLocales.toLanguageTags())
    }

    @Test fun existingChoiceWins() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(LocaleManager::class.java)
        manager.applicationLocales = LocaleList.forLanguageTags("ja")
        Language.wrap(app)
        assertEquals("ja", manager.applicationLocales.toLanguageTags())
    }

    @Config(sdk = [32], qualifiers = "+ja")
    @Test fun oldAndroidUsesStoredLanguage() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals("语言", Language.wrap(app).getString(gg.neighbor.musedive.R.string.details_language))
        Language.choose(app, "ja")
        assertEquals("言語", Language.wrap(app).getString(gg.neighbor.musedive.R.string.details_language))
    }
}
