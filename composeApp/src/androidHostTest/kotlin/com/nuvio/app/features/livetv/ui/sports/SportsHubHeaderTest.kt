package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h800dp")
class SportsHubHeaderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun clockKeepsItsOwnSpaceOnPhonesAndSharesTheHeaderOnTablets() {
        val width = mutableStateOf(320.dp)
        compose.setContent {
            NuvioTheme {
                Box(Modifier.width(width.value)) {
                    SportsHubHeader(title = "Sports", time = "9:59 PM", onBack = {}) {
                        Box(Modifier.size(16.dp))
                        Box(Modifier.size(48.dp).testTag("multiview"))
                        Box(Modifier.size(48.dp).testTag("refresh"))
                        Box(Modifier.size(48.dp).testTag("settings"))
                    }
                }
            }
        }
        val clock = compose.onNodeWithText("9:59 PM").assertIsDisplayed()
        val firstAction = compose.onNodeWithTag("multiview").assertIsDisplayed()
        val lastAction = compose.onNodeWithTag("settings").assertIsDisplayed()
        compose.onNodeWithText("Sports").assertIsDisplayed()
        val phoneClock = clock.fetchSemanticsNode().boundsInRoot
        assertTrue(phoneClock.top >= lastAction.fetchSemanticsNode().boundsInRoot.bottom)

        compose.runOnIdle { width.value = 760.dp }
        val tabletClock = clock.fetchSemanticsNode().boundsInRoot
        val action = firstAction.fetchSemanticsNode().boundsInRoot
        assertTrue(tabletClock.right <= action.left)
        assertTrue(tabletClock.center.y in action.top..action.bottom)
        compose.onNodeWithText("Sports").assertIsDisplayed()
        lastAction.assertIsDisplayed()
    }
}
