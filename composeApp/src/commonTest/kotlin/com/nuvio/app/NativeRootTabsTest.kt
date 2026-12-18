package com.nuvio.app

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.nuvio.app.core.ui.NativeNavigationTab
import com.nuvio.app.features.settings.SettingsPage
import com.nuvio.app.features.settings.previousPage
import com.nuvio.app.navigation.LiveTvSportsGameRoute
import com.nuvio.app.navigation.LiveTvSportsRoute
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.TabsRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NativeRootTabsTest {
    @Test
    fun sharedTabletRootTracksHomeLibraryAndNativeStackChanges() {
        val gate = AppGateController()
        val selection = gate.tabletTab
        assertEquals(AppScreenTab.Home, selection.value)
        for (tab in listOf("Library", "Home", "LiveTv", "Sports", "Settings", "Search", "Home")) {
            gate.selectTabletTab(tab)
            assertEquals(tab, selection.value.name)
        }
        gate.selectTabletTab("unknown")
        assertEquals(AppScreenTab.Home, selection.value)
    }

    @Test
    fun liveTvAndSportsNamesMapAcrossTheNativeBoundary() {
        assertEquals(AppScreenTab.LiveTv, AppScreenTab.fromName("LiveTv"))
        assertEquals(AppScreenTab.LiveTv, AppScreenTab.fromName("livetv"))
        assertEquals(AppScreenTab.Sports, AppScreenTab.fromName("Sports"))
        assertEquals(NativeNavigationTab.LiveTv, NativeNavigationTab.fromName("LiveTv"))
        assertEquals(NativeNavigationTab.Sports, NativeNavigationTab.fromName("Sports"))

        for (tab in AppScreenTab.entries) {
            assertEquals(tab, tab.toNativeNavigationTab().toAppScreenTab())
        }
    }

    @Test
    fun profileTabOpensSettingsRootAndSettingsLeavesKeepTheirBackPath() {
        assertEquals(AppScreenTab.Settings, AppScreenTab.fromName("Settings"))
        assertEquals(
            listOf(
                AppScreenTab.Home,
                AppScreenTab.Search,
                AppScreenTab.Library,
                AppScreenTab.LiveTv,
                AppScreenTab.Sports,
                AppScreenTab.Settings,
            ),
            AppScreenTab.entries,
        )
        assertEquals(null, SettingsPage.Root.previousPage())
        assertEquals(SettingsPage.Root, SettingsPage.Account.previousPage())
    }

    @Test
    fun nativeProfileSelectionChangesTheRenderedRootFromHomeToSettings() {
        val selection = resolveNativeRootTabSelection(
            currentRouteIsRoot = true,
            selectedTab = AppScreenTab.Home,
            requestedTab = AppScreenTab.fromName("Settings"),
        )

        assertEquals(AppScreenTab.Settings, selection.selectedTab)
        assertEquals(AppRootContent.Settings, selection.selectedTab.toRootContent())
        assertFalse(selection.isReselection)
    }

    @Test
    fun nativeRootReselectOnlyActsOnTheCurrentRootAndDeepRoutesIgnoreTabRequests() {
        val reselected = resolveNativeRootTabSelection(
            currentRouteIsRoot = true,
            selectedTab = AppScreenTab.Settings,
            requestedTab = AppScreenTab.Settings,
        )
        val deepRoute = resolveNativeRootTabSelection(
            currentRouteIsRoot = false,
            selectedTab = AppScreenTab.Settings,
            requestedTab = AppScreenTab.Home,
        )

        assertEquals(AppScreenTab.Settings, reselected.selectedTab)
        assertEquals(AppRootContent.Settings, reselected.selectedTab.toRootContent())
        assertEquals(true, reselected.isReselection)
        assertEquals(AppScreenTab.Settings, deepRoute.selectedTab)
        assertFalse(deepRoute.isReselection)
    }

    @Test
    fun hidingEitherTabKeepsSelectionOnAVisibleRoot() {
        assertEquals(AppScreenTab.LiveTv, rootTabVisibilityFallback(AppScreenTab.Sports, true, false))
        assertEquals(AppScreenTab.Home, rootTabVisibilityFallback(AppScreenTab.Sports, false, false))
        assertEquals(AppScreenTab.Sports, rootTabVisibilityFallback(AppScreenTab.Sports, false, true))
        assertEquals(AppScreenTab.Sports, rootTabVisibilityFallback(AppScreenTab.LiveTv, false, true))
        assertEquals(AppScreenTab.Home, rootTabVisibilityFallback(AppScreenTab.LiveTv, false, false))
        assertEquals(AppScreenTab.LiveTv, rootTabVisibilityFallback(AppScreenTab.LiveTv, true, false))
    }

    @Test
    fun openingVisibleSportsUsesItsOwnRootInNativeAndComposeNavigation() {
        for (useNativeNavigation in listOf(false, true)) {
            val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
            var selected = AppScreenTab.Home

            nav.openSportsRoot(true, useNativeNavigation, "Sports") { selected = it }

            assertEquals(AppScreenTab.Sports, selected)
            assertEquals(TabsRoute, nav.currentRoute)
        }
    }

    @Test
    fun hiddenSportsKeepsItsLegacyLiveTvRoute() {
        for (useNativeNavigation in listOf(false, true)) {
            val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
            var selected = AppScreenTab.Home

            nav.openSportsRoot(false, useNativeNavigation, "Sports") { selected = it }

            assertEquals(AppScreenTab.LiveTv, selected)
            assertEquals(LiveTvSportsRoute("Sports"), nav.currentRoute)
        }
    }

    @Test
    fun nativeSportsNotificationSelectsAndTargetsTheSportsStack() {
        val nav = NuvioNavigator(NavBackStack<NavKey>(TabsRoute))
        var selected = AppScreenTab.Home

        nav.openSportsGameNotification("game", "Sports", true, true) { selected = it }

        assertEquals(AppScreenTab.Sports, selected)
        assertEquals("Sports", (nav.currentRoute as LiveTvSportsGameRoute).preferredTabName)
    }
}
