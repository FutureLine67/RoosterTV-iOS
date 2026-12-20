package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import com.nuvio.app.features.usenet.UsenetRepository
import nuvio.composeapp.generated.resources.compose_settings_page_usenet
import nuvio.composeapp.generated.resources.settings_integrations_usenet_description
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.CINEMETA_MANIFEST_URL
import com.nuvio.app.features.search.SearchHistoryRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_settings_page_addons
import nuvio.composeapp.generated.resources.compose_settings_page_media_servers
import nuvio.composeapp.generated.resources.compose_settings_page_plugins
import nuvio.composeapp.generated.resources.settings_content_discovery_addons_description
import nuvio.composeapp.generated.resources.settings_content_discovery_addons_description_appstore
import nuvio.composeapp.generated.resources.settings_content_discovery_media_servers_description
import nuvio.composeapp.generated.resources.settings_content_discovery_plugins_description
import nuvio.composeapp.generated.resources.collections_editor_add_source
import nuvio.composeapp.generated.resources.compose_settings_root_livetv_description
import nuvio.composeapp.generated.resources.settings_content_discovery_section_search
import nuvio.composeapp.generated.resources.settings_content_discovery_recent_searches
import nuvio.composeapp.generated.resources.settings_content_discovery_recent_searches_description
import nuvio.composeapp.generated.resources.settings_content_discovery_cinemeta
import nuvio.composeapp.generated.resources.settings_content_discovery_cinemeta_description
import nuvio.composeapp.generated.resources.settings_content_discovery_catalog
import nuvio.composeapp.generated.resources.settings_content_discovery_my_sources
import nuvio.composeapp.generated.resources.settings_content_discovery_my_sources_description
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.contentDiscoveryContent(
    isTablet: Boolean,
    showPluginsEntry: Boolean,
    onAddonsClick: () -> Unit,
    onPluginsClick: () -> Unit,
    onIptvClick: () -> Unit,
    onUsenetSourceClick: () -> Unit,
    onMediaServersClick: () -> Unit,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.collections_editor_add_source),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = "IPTV",
                    description = stringResource(Res.string.compose_settings_root_livetv_description),
                    isTablet = isTablet,
                    onClick = onIptvClick,
                )
                if (AppFeaturePolicy.pluginsEnabled) SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_addons),
                    description = stringResource(
                        if (AppFeaturePolicy.personalMediaAddonCopyEnabled) {
                            Res.string.settings_content_discovery_addons_description_appstore
                        } else {
                            Res.string.settings_content_discovery_addons_description
                        },
                    ),
                    isTablet = isTablet,
                    onClick = onAddonsClick,
                ) else {
                    val addons by remember {
                        AddonRepository.initialize()
                        AddonRepository.uiState
                    }.collectAsStateWithLifecycle()
                    val catalog = addons.addons.firstOrNull { it.manifestUrl == CINEMETA_MANIFEST_URL }
                    if (catalog != null) {
                        var choosingCatalog by remember { mutableStateOf(false) }
                        val title = stringResource(Res.string.settings_content_discovery_catalog)
                        val cinemeta = stringResource(Res.string.settings_content_discovery_cinemeta)
                        val mySources = stringResource(Res.string.settings_content_discovery_my_sources)
                        SettingsNavigationRow(
                            title = title,
                            description = if (catalog.enabled) cinemeta else mySources,
                            isTablet = isTablet,
                            onClick = { choosingCatalog = true },
                        )
                        if (choosingCatalog) {
                            SettingsChoiceDialog(
                                title = title,
                                options = listOf(true, false),
                                selected = catalog.enabled,
                                label = { if (it) cinemeta else mySources },
                                description = {
                                    stringResource(if (it) Res.string.settings_content_discovery_cinemeta_description
                                        else Res.string.settings_content_discovery_my_sources_description)
                                },
                                onSelect = {
                                    AddonRepository.setAddonEnabled(CINEMETA_MANIFEST_URL, it)
                                    choosingCatalog = false
                                },
                                onDismiss = { choosingCatalog = false },
                            )
                        }
                    }
                }
                SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_media_servers),
                    description = stringResource(Res.string.settings_content_discovery_media_servers_description),
                    isTablet = isTablet,
                    onClick = onMediaServersClick,
                )
                if (UsenetRepository.isSupported) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.compose_settings_page_usenet),
                        description = stringResource(Res.string.settings_integrations_usenet_description),
                        isTablet = isTablet,
                        onClick = onUsenetSourceClick,
                    )
                }
                if (showPluginsEntry) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.compose_settings_page_plugins),
                        description = stringResource(Res.string.settings_content_discovery_plugins_description),
                        isTablet = isTablet,
                        onClick = onPluginsClick,
                    )
                }
            }
        }
    }

    item {
        val recentSearchesEnabled by remember {
            SearchHistoryRepository.ensureLoaded()
            SearchHistoryRepository.enabled
        }.collectAsStateWithLifecycle()

        SettingsSection(
            title = stringResource(Res.string.settings_content_discovery_section_search),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_content_discovery_recent_searches),
                    description = stringResource(Res.string.settings_content_discovery_recent_searches_description),
                    checked = recentSearchesEnabled,
                    isTablet = isTablet,
                    onCheckedChange = SearchHistoryRepository::setEnabled,
                )
            }
        }
    }
}
