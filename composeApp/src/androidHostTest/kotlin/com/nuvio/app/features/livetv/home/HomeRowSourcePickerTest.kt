package com.nuvio.app.features.livetv.home

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.model.ChannelGroup
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Actual source-page component used by HomeRowEditSheet; no provider/account is needed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeRowSourcePickerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sourceSelectionIsVisibleAndBackDoesNotPickOrReplaceTheSavedRow() {
        val original = HomeLiveRow("stable", HomeLiveRow.KIND_CHANNELS, ChannelGroup.FAVORITES, title = "Evening", after = "continue")
        val draft = mutableStateOf(original)
        var backed = 0
        val choices = listOf(HomeRowSourceChoice(ChannelGroup.FAVORITES, "Favorites"), HomeRowSourceChoice(ChannelGroup.RECENT, "Recent"))
        compose.setContent {
            NuvioTheme {
                HomeRowSourcePanel("Channels", choices, draft.value.source, "No sources", onBack = { backed++ }) {
                    draft.value = withHomeRowSource(draft.value, it)
                }
            }
        }
        compose.onNodeWithText("Favorites").assertIsSelected()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals(1, backed); assertEquals(original, draft.value) }
        compose.onNodeWithText("Recent").performClick()
        compose.onNodeWithText("Recent").assertIsSelected()
        compose.runOnIdle { assertEquals(original.copy(source = ChannelGroup.RECENT), draft.value) }
    }

    @Test fun unavailableSavedSelectionCannotBePickedButCanBeExplicitlyReplaced() {
        val original = HomeLiveRow("stable", HomeLiveRow.KIND_VOD, "group:movie:offline:films", title = "Evening", label = "Provider films")
        val draft = mutableStateOf(original)
        val choices = keepUnavailableHomeSource(listOf(HomeRowSourceChoice(HomeLiveRow.VOD_CONTINUE, "Continue Watching")),
            original.source, "Saved source unavailable", "Your saved source is kept")
        compose.setContent {
            NuvioTheme {
                HomeRowSourcePanel("On Demand", choices, draft.value.source, "No sources", onBack = {}) {
                    draft.value = withHomeRowSource(draft.value, it)
                }
            }
        }
        compose.onNodeWithText("Saved source unavailable").assertIsNotEnabled().assertIsSelected()
        compose.runOnIdle { assertEquals(original, draft.value) }
        compose.onNodeWithText("Continue Watching").performClick()
        compose.onNodeWithText("Continue Watching").assertIsSelected()
        compose.runOnIdle { assertEquals(original.copy(source = HomeLiveRow.VOD_CONTINUE, label = ""), draft.value) }
    }

    @Test fun allSportsIsASelectableChoiceAlongsideTheNonSelectableHeading() {
        val draft = mutableStateOf(HomeLiveRow("stable", HomeLiveRow.KIND_SPORTS, "league:nfl"))
        val choices = listOf(HomeRowSourceChoice("", "All Sports"), HomeRowSourceChoice("", "Sports", heading = true),
            HomeRowSourceChoice("league:nfl", "NFL"))
        compose.setContent {
            NuvioTheme {
                HomeRowSourcePanel("Sports to show", choices, draft.value.source, "No sources", onBack = {}) {
                    draft.value = withHomeRowSource(draft.value, it)
                }
            }
        }
        compose.onNodeWithText("NFL").assertIsSelected()
        compose.onNodeWithText("All Sports").performClick()
        compose.onNodeWithText("All Sports").assertIsSelected()
        compose.runOnIdle { assertEquals("", draft.value.source) }
    }
}
