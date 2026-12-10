package com.nuvio.app

import com.nuvio.app.core.ui.NativeNavigationTab

enum class AppScreenTab {
    Home,
    Search,
    Library,
    LiveTv,
    Sports,
    Settings,
    ;

    companion object {
        fun fromName(name: String): AppScreenTab =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Home
    }
}

internal enum class AppRootContent {
    Home,
    Search,
    Library,
    LiveTv,
    Sports,
    Settings,
}

internal fun AppScreenTab.toRootContent(): AppRootContent = when (this) {
    AppScreenTab.Home -> AppRootContent.Home
    AppScreenTab.Search -> AppRootContent.Search
    AppScreenTab.Library -> AppRootContent.Library
    AppScreenTab.LiveTv -> AppRootContent.LiveTv
    AppScreenTab.Sports -> AppRootContent.Sports
    AppScreenTab.Settings -> AppRootContent.Settings
}

internal data class NativeRootTabSelection(
    val selectedTab: AppScreenTab,
    val isReselection: Boolean,
)

internal fun resolveNativeRootTabSelection(
    currentRouteIsRoot: Boolean,
    selectedTab: AppScreenTab,
    requestedTab: AppScreenTab,
): NativeRootTabSelection {
    if (!currentRouteIsRoot) return NativeRootTabSelection(selectedTab, isReselection = false)
    if (requestedTab == selectedTab) return NativeRootTabSelection(selectedTab, isReselection = true)
    return NativeRootTabSelection(requestedTab, isReselection = false)
}

internal fun AppScreenTab.toNativeNavigationTab(): NativeNavigationTab = when (this) {
    AppScreenTab.Home -> NativeNavigationTab.Home
    AppScreenTab.Search -> NativeNavigationTab.Search
    AppScreenTab.Library -> NativeNavigationTab.Library
    AppScreenTab.LiveTv -> NativeNavigationTab.LiveTv
    AppScreenTab.Sports -> NativeNavigationTab.Sports
    AppScreenTab.Settings -> NativeNavigationTab.Settings
}

internal fun NativeNavigationTab.toAppScreenTab(): AppScreenTab = when (this) {
    NativeNavigationTab.Home -> AppScreenTab.Home
    NativeNavigationTab.Search -> AppScreenTab.Search
    NativeNavigationTab.Library -> AppScreenTab.Library
    NativeNavigationTab.LiveTv -> AppScreenTab.LiveTv
    NativeNavigationTab.Sports -> AppScreenTab.Sports
    NativeNavigationTab.Settings -> AppScreenTab.Settings
}

/** Keep the root selection reachable when a synced tab visibility setting changes. */
internal fun rootTabVisibilityFallback(
    selectedTab: AppScreenTab,
    showLiveTv: Boolean,
    showSports: Boolean,
): AppScreenTab = when {
    selectedTab == AppScreenTab.LiveTv && !showLiveTv ->
        if (showSports) AppScreenTab.Sports else AppScreenTab.Home
    selectedTab == AppScreenTab.Sports && !showSports ->
        if (showLiveTv) AppScreenTab.LiveTv else AppScreenTab.Home
    else -> selectedTab
}
