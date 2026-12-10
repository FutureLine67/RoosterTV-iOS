package com.nuvio.app

import com.nuvio.app.core.ui.NativeNavigationTab
import com.nuvio.app.navigation.LiveTvSportsGameRoute
import com.nuvio.app.navigation.LiveTvSportsRoute
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.PlayerRoute
import com.nuvio.app.navigation.TabsRoute
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals

class SportsNavigationTest {
    @Test
    fun sportsHasAStableNameAndSitsImmediatelyAfterLiveTv() {
        val tabs = AppScreenTab.entries
        assertEquals(AppScreenTab.Sports, tabs[tabs.indexOf(AppScreenTab.LiveTv) + 1])
        assertEquals(AppScreenTab.LiveTv, AppScreenTab.fromName("LiveTv"))
        assertEquals(AppScreenTab.LiveTv, AppScreenTab.fromName("livetv"))
        assertEquals(AppScreenTab.Sports, AppScreenTab.fromName("Sports"))
        assertEquals(AppScreenTab.Sports, AppScreenTab.fromName("sports"))
        assertEquals(NativeNavigationTab.LiveTv, NativeNavigationTab.fromName("LiveTv"))
        assertEquals(NativeNavigationTab.Sports, NativeNavigationTab.fromName("Sports"))
        for (tab in tabs) assertEquals(tab, tab.toNativeNavigationTab().toAppScreenTab())
    }

    @Test
    fun hiddenLiveTvAndSportsSelectionsFallBackToAnotherVisibleRoot() {
        assertEquals(AppScreenTab.LiveTv, rootTabVisibilityFallback(AppScreenTab.Sports, true, false))
        assertEquals(AppScreenTab.Home, rootTabVisibilityFallback(AppScreenTab.Sports, false, false))
        assertEquals(AppScreenTab.Sports, rootTabVisibilityFallback(AppScreenTab.Sports, false, true))
        assertEquals(AppScreenTab.Sports, rootTabVisibilityFallback(AppScreenTab.LiveTv, false, true))
        assertEquals(AppScreenTab.Home, rootTabVisibilityFallback(AppScreenTab.LiveTv, false, false))
        assertEquals(AppScreenTab.LiveTv, rootTabVisibilityFallback(AppScreenTab.LiveTv, true, false))
    }

    @Test
    fun hidingLiveTvAndSportsDoesNotChangeOtherRootSelections() {
        for (tab in AppScreenTab.entries.filter { it != AppScreenTab.Sports && it != AppScreenTab.LiveTv }) {
            assertEquals(tab, rootTabVisibilityFallback(tab, false, false))
        }
    }

    @Test
    fun sportsEntryReturnsToTheRootWithoutDuplicatingIt() {
        val stack = NavBackStack<NavKey>(TabsRoute, LiveTvSportsRoute("Sports"))
        val nav = NuvioNavigator(stack)
        var selected = AppScreenTab.LiveTv
        repeat(2) { nav.openSportsRoot(true, false, "Sports") { selected = it } }
        assertEquals(AppScreenTab.Sports, selected)
        assertEquals(listOf(TabsRoute), nav.routes)
    }

    @Test
    fun gameNotificationAndPlayerBackReturnToSports() {
        val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
        var selected = AppScreenTab.Home
        nav.openSportsGameNotification("game", "Sports", true, false) { selected = it }
        val game = LiveTvSportsGameRoute("game", "Sports")
        val player = PlayerRoute(1L)
        nav.navigate(player)
        nav.popBackStack(player)
        assertEquals(game, nav.currentRoute)
        nav.popBackStack(game)
        assertEquals(TabsRoute, nav.currentRoute)
        assertEquals(AppScreenTab.Sports, selected)
    }

    @Test
    fun visibleNativeSportsOpensItsOwnRootAndHiddenSportsKeepsLegacyAccess() {
        for (native in listOf(false, true)) {
            val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
            var selected = AppScreenTab.Home
            nav.openSportsRoot(true, native, "Sports") { selected = it }
            assertEquals(AppScreenTab.Sports, selected)
            assertEquals(TabsRoute, nav.currentRoute)
        }
        for (native in listOf(false, true)) {
            val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
            var selected = AppScreenTab.Home
            nav.openSportsRoot(false, native, "Sports") { selected = it }
            assertEquals(AppScreenTab.LiveTv, selected)
            assertEquals(LiveTvSportsRoute("Sports"), nav.currentRoute)
        }
        val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
        var selected = AppScreenTab.Home
        nav.openSportsGameNotification("hidden", "Sports", false, false) { selected = it }
        assertEquals(AppScreenTab.LiveTv, selected)
        assertEquals(listOf(TabsRoute, LiveTvSportsGameRoute("hidden", "Sports")), nav.routes)
    }

    @Test
    fun nativeSportsNotificationSelectsSportsAndTargetsItsStack() {
        val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
        var selected = AppScreenTab.Home

        nav.openSportsGameNotification("game", "Sports", true, true) { selected = it }

        assertEquals(AppScreenTab.Sports, selected)
        assertEquals("Sports", (nav.currentRoute as LiveTvSportsGameRoute).preferredTabName)
    }
}
