package com.nuvio.app

import com.nuvio.app.navigation.TabsRoute
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerticalBarPolicyTest {
    @Test
    fun sportsTabUsesParentPaddingWhileHomeAndLibraryDrawUnderTheBar() {
        assertFalse(TabsRoute.drawsUnderVerticalBar(AppScreenTab.Sports))
        assertTrue(TabsRoute.drawsUnderVerticalBar(AppScreenTab.Home))
        assertTrue(TabsRoute.drawsUnderVerticalBar(AppScreenTab.Library))
    }
}
