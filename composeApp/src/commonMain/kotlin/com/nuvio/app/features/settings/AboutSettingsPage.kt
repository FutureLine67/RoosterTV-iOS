package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.isIos
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rooster_about_nuvio
import nuvio.composeapp.generated.resources.rooster_about_thanks
import nuvio.composeapp.generated.resources.rooster_about_projects
import nuvio.composeapp.generated.resources.rooster_about_maintainer
import nuvio.composeapp.generated.resources.about_licenses_attributions_subtitle
import nuvio.composeapp.generated.resources.about_ios_fork_maintainer
import nuvio.composeapp.generated.resources.about_ios_source_description
import nuvio.composeapp.generated.resources.about_ios_source_title
import nuvio.composeapp.generated.resources.about_supporters_contributors_subtitle
import nuvio.composeapp.generated.resources.compose_about_made_with
import nuvio.composeapp.generated.resources.compose_about_version_format
import nuvio.composeapp.generated.resources.compose_settings_page_licenses_attributions
import nuvio.composeapp.generated.resources.compose_settings_page_privacy_policy
import nuvio.composeapp.generated.resources.compose_settings_page_supporters_contributors
import nuvio.composeapp.generated.resources.compose_settings_root_about_section
import nuvio.composeapp.generated.resources.compose_settings_root_check_updates_description
import nuvio.composeapp.generated.resources.compose_settings_root_check_updates_title
import nuvio.composeapp.generated.resources.compose_settings_root_privacy_policy_description
import nuvio.composeapp.generated.resources.sideload_update_description
import nuvio.composeapp.generated.resources.sideload_update_title
import nuvio.composeapp.generated.resources.updates_debug_test_description
import nuvio.composeapp.generated.resources.updates_debug_test_title
import org.jetbrains.compose.resources.stringResource
import nuvio.composeapp.generated.resources.ios_availability_intro
import nuvio.composeapp.generated.resources.ios_availability_page_title

private const val PRIVACY_POLICY_URL = "https://roostertv.nolanslab.cc/privacy.html"

internal fun LazyListScope.aboutSettingsContent(
    isTablet: Boolean,
    onSupportersContributorsClick: () -> Unit,
    onLicensesAttributionsClick: () -> Unit,
    onIosAvailabilityClick: () -> Unit,
    onCheckForUpdatesClick: (() -> Unit)?,
    onTestUpdateBannerClick: (() -> Unit)?,
    showSupportersContributorsPage: Boolean,
) {
    item(key = "rooster-about-me") {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(Res.string.rooster_about_nuvio),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(Res.string.rooster_about_thanks),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(Res.string.rooster_about_projects),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(Res.string.rooster_about_maintainer),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    item {
        val uriHandler = LocalUriHandler.current
        SettingsSection(
            title = stringResource(Res.string.compose_settings_root_about_section),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                if (isIos) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.ios_availability_page_title),
                        description = stringResource(Res.string.ios_availability_intro),
                        icon = SettingsPage.IosAvailability.icon,
                        isTablet = isTablet,
                        onClick = onIosAvailabilityClick,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                }
                if (showSupportersContributorsPage) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.compose_settings_page_supporters_contributors),
                        description = stringResource(Res.string.about_supporters_contributors_subtitle),
                        icon = SettingsPage.SupportersContributors.icon,
                        isTablet = isTablet,
                        onClick = onSupportersContributorsClick,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                }
                SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_privacy_policy),
                    description = stringResource(Res.string.compose_settings_root_privacy_policy_description),
                    icon = Icons.Rounded.Policy,
                    isTablet = isTablet,
                    onClick = { uriHandler.openUri(PRIVACY_POLICY_URL) },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.about_ios_source_title),
                    description = stringResource(Res.string.about_ios_source_description),
                    isTablet = isTablet,
                    onClick = { uriHandler.openUri(IOS_SOURCE_URL) },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.about_ios_fork_maintainer),
                    description = null,
                    isTablet = isTablet,
                    onClick = { uriHandler.openUri(IOS_MAINTAINER_URL) },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_licenses_attributions),
                    description = stringResource(Res.string.about_licenses_attributions_subtitle),
                    icon = SettingsPage.LicensesAttributions.icon,
                    isTablet = isTablet,
                    onClick = onLicensesAttributionsClick,
                )
                if (onCheckForUpdatesClick != null) {
                    if (!isIos) {
                        SettingsGroupDivider(isTablet = isTablet)
                        UpdateChannelSettingsRow(isTablet = isTablet)
                    }
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(
                            if (isIos) Res.string.sideload_update_title else Res.string.compose_settings_root_check_updates_title,
                        ),
                        description = stringResource(
                            if (isIos) Res.string.sideload_update_description else Res.string.compose_settings_root_check_updates_description,
                        ),
                        icon = SettingsSearchTarget.CheckForUpdates.icon,
                        isTablet = isTablet,
                        onClick = onCheckForUpdatesClick,
                    )
                }
                if (com.nuvio.app.isIos && onCheckForUpdatesClick == null) {
                    SettingsGroupDivider(isTablet = isTablet)
                    AppleReleaseCheck(isTablet)
                }
                if (onTestUpdateBannerClick != null) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.updates_debug_test_title),
                        description = stringResource(Res.string.updates_debug_test_description),
                        icon = Icons.Default.BugReport,
                        isTablet = isTablet,
                        onClick = onTestUpdateBannerClick,
                    )
                }
            }
        }
    }
    settingsFooterContent(isTablet)
}

internal fun LazyListScope.settingsFooterContent(isTablet: Boolean) {
    item {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = if (isTablet) 20.dp else 16.dp),
        ) {
            MemberBrandWordmark(
                height = if (isTablet) 30.dp else 26.dp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            androidx.compose.foundation.layout.Spacer(
                modifier = Modifier.height(if (isTablet) 10.dp else 8.dp),
            )
            Text(
                text = stringResource(Res.string.compose_about_made_with),
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(
                    Res.string.compose_about_version_format,
                    AppVersionConfig.VERSION_NAME,
                    AppVersionConfig.VERSION_CODE,
                ),
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@kotlinx.serialization.Serializable
private data class AppleRelease(val version: String)

@Composable
private fun AppleReleaseCheck(isTablet: Boolean) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    SettingsNavigationRow(
        title = stringResource(Res.string.compose_settings_root_check_updates_title),
        description = if (checking) "Checking RoosterTV…" else "Compare this version with the latest iOS release.",
        icon = SettingsSearchTarget.CheckForUpdates.icon,
        isTablet = isTablet,
        onClick = {
            if (!checking) {
                checking = true
                scope.launch {
                    try {
                        val response = com.nuvio.app.features.addons.httpRequestRaw(
                            "GET", "https://roostertv.nolanslab.cc/downloads/ios/info", mapOf("Accept" to "application/json"), "",
                        )
                        check(response.status == 200)
                        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                        val current = AppVersionConfig.VERSION_NAME
                        val latest = json.decodeFromString(AppleRelease.serializer(), response.body).version.removePrefix("v")
                        result = if (current == latest) "You're using the latest version ($current)."
                            else "Installed version $current. Latest RoosterTV release $latest. Update through your installation channel."
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        result = "Could not reach RoosterTV. Check your connection and try again."
                    } finally {
                        checking = false
                    }
                }
            }
        },
    )
    com.nuvio.app.core.ui.NuvioStatusModal(
        title = "RoosterTV updates",
        message = result.orEmpty(),
        isVisible = result != null,
        onConfirm = { result = null },
    )
}
