package com.nuvio.app.features.updater

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.addons.httpRequestRaw
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.action_update
import nuvio.composeapp.generated.resources.sideload_update_altstore_description
import nuvio.composeapp.generated.resources.sideload_update_available_message
import nuvio.composeapp.generated.resources.sideload_update_available_title
import nuvio.composeapp.generated.resources.sideload_update_browser_unavailable
import nuvio.composeapp.generated.resources.sideload_update_chooser_message
import nuvio.composeapp.generated.resources.sideload_update_chooser_title
import nuvio.composeapp.generated.resources.sideload_update_client_unavailable
import nuvio.composeapp.generated.resources.sideload_update_feather_description
import nuvio.composeapp.generated.resources.sideload_update_install_with
import nuvio.composeapp.generated.resources.sideload_update_ipa_unavailable
import nuvio.composeapp.generated.resources.sideload_update_loading
import nuvio.composeapp.generated.resources.sideload_update_releases
import nuvio.composeapp.generated.resources.sideload_update_retry
import nuvio.composeapp.generated.resources.sideload_update_sidestore_description
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSDate
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication

private const val IOS_APP_SOURCE_URL =
    "https://raw.githubusercontent.com/CoreyHayward/NuvioPlusIPTV-IOS/ios-source/distribution/source.json"
private const val IOS_RELEASES_URL =
    "https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/releases"
private const val APP_SOURCE_MAX_BYTES = 512 * 1024
private const val UPDATE_BANNER_ANNOUNCED_TAG_KEY = "ios_sideload_update_announced_release_tag"
private const val UPDATE_BANNER_NEXT_CHECK_KEY = "ios_sideload_update_next_check_at"
private const val UPDATE_BANNER_CHECK_INTERVAL_SECONDS = 6 * 60 * 60.0
private const val UPDATE_BANNER_RETRY_INTERVAL_SECONDS = 15 * 60.0
private const val ANDROID_VERSION_CODE_BUILD_SCALE = 100
private val EXPECTED_IPA_URL = Regex(
    "^https://github\\.com/CoreyHayward/NuvioPlusIPTV-IOS/releases/download/[^/?#]+/Nuvio-full-unsigned-arm64\\.ipa$",
)
private val EXPECTED_RELEASE_TAG = Regex("^ios-v(.+)-build([0-9]+)$")

private data class LatestIosRelease(
    val version: String,
    val buildVersion: String,
    val tag: String,
    val downloadUrl: String,
) {
    fun isNewerThanInstalled(): Boolean {
        val remoteVersion = VersionUtils.parse(version) ?: return false
        val installedVersion = VersionUtils.parse(AppVersionConfig.VERSION_NAME) ?: return false
        val versionComparison = remoteVersion.compareTo(installedVersion)
        if (versionComparison != 0) return versionComparison > 0

        val remoteBuild = buildVersion.toLongOrNull() ?: return false
        return remoteBuild > currentIosBuildVersion()
    }
}

// The shared generated version code scales the iOS build number by 100 for Android.
private fun currentIosBuildVersion(): Long =
    NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion")
        ?.toString()
        ?.toLongOrNull()
        ?: (AppVersionConfig.VERSION_CODE / ANDROID_VERSION_CODE_BUILD_SCALE).toLong()

private enum class SideloadUpdateError {
    IpaUnavailable,
    BrowserUnavailable,
}

@Composable
internal actual fun rememberSideloadUpdateAction(): (() -> Unit)? {
    val scope = rememberCoroutineScope()
    var showChooser by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var isOpeningTarget by remember { mutableStateOf(false) }
    var ipaUrl by remember { mutableStateOf<String?>(null) }
    var unavailableTarget by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<SideloadUpdateError?>(null) }

    fun openExternalUrl(value: String, targetName: String) {
        val url = NSURL.URLWithString(value)
        if (url == null) {
            if (targetName == "GitHub releases") {
                error = SideloadUpdateError.BrowserUnavailable
            } else {
                unavailableTarget = targetName
            }
            return
        }

        isOpeningTarget = true
        unavailableTarget = null
        error = null
        UIApplication.sharedApplication.openURL(
            url = url,
            options = emptyMap<Any?, Any>(),
            completionHandler = { opened ->
                isOpeningTarget = false
                if (opened) {
                    showChooser = false
                } else if (targetName == "GitHub releases") {
                    error = SideloadUpdateError.BrowserUnavailable
                } else {
                    unavailableTarget = targetName
                }
            },
        )
    }

    fun loadLatestIpa() {
        unavailableTarget = null
        error = null
        isLoading = true
        scope.launch {
            try {
                val release = fetchLatestIosRelease()
                NSUserDefaults.standardUserDefaults.setObject(
                    release.tag,
                    forKey = UPDATE_BANNER_ANNOUNCED_TAG_KEY,
                )
                ipaUrl = release.downloadUrl
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ipaUrl = null
                error = SideloadUpdateError.IpaUnavailable
            } finally {
                isLoading = false
            }
        }
    }

    val openChooser: () -> Unit = {
        showChooser = true
        ipaUrl = null
        loadLatestIpa()
    }

    if (showChooser) {
        val canOpenIpa = ipaUrl != null && !isLoading && !isOpeningTarget
        DialogSurface(
            onDismissRequest = { if (!isOpeningTarget) showChooser = false },
            title = stringResource(Res.string.sideload_update_chooser_title),
            message = stringResource(Res.string.sideload_update_chooser_message),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6),
            ) {
                if (isLoading) {
                    DialogOption(
                        text = stringResource(Res.string.sideload_update_loading),
                        selected = false,
                        enabled = false,
                        onClick = {},
                        role = Role.Button,
                    )
                }

                error?.let { currentError ->
                    val message = when (currentError) {
                        SideloadUpdateError.IpaUnavailable ->
                            stringResource(Res.string.sideload_update_ipa_unavailable)
                        SideloadUpdateError.BrowserUnavailable ->
                            stringResource(Res.string.sideload_update_browser_unavailable)
                    }
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                unavailableTarget?.let { target ->
                    Text(
                        text = stringResource(
                            Res.string.sideload_update_client_unavailable,
                            target,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                DialogOption(
                    text = stringResource(Res.string.sideload_update_install_with, "SideStore"),
                    description = stringResource(Res.string.sideload_update_sidestore_description),
                    selected = false,
                    enabled = canOpenIpa,
                    onClick = {
                        ipaUrl?.let { ipa ->
                            openExternalUrl(
                                "sidestore://install?url=${ipa.encodeURLParameter()}",
                                "SideStore",
                            )
                        }
                    },
                    role = Role.Button,
                )
                DialogOption(
                    text = stringResource(Res.string.sideload_update_install_with, "Feather"),
                    description = stringResource(Res.string.sideload_update_feather_description),
                    selected = false,
                    enabled = canOpenIpa,
                    onClick = {
                        ipaUrl?.let { ipa ->
                            openExternalUrl("feather://install/$ipa", "Feather")
                        }
                    },
                    role = Role.Button,
                )
                DialogOption(
                    text = stringResource(Res.string.sideload_update_install_with, "AltStore Classic"),
                    description = stringResource(Res.string.sideload_update_altstore_description),
                    selected = false,
                    enabled = canOpenIpa,
                    onClick = {
                        ipaUrl?.let { ipa ->
                            openExternalUrl(
                                "altstore-classic://install?url=${ipa.encodeURLParameter()}",
                                "AltStore Classic",
                            )
                        }
                    },
                    role = Role.Button,
                )

                if (error == SideloadUpdateError.IpaUnavailable) {
                    DialogButton(
                        text = stringResource(Res.string.sideload_update_retry),
                        onClick = ::loadLatestIpa,
                        modifier = Modifier.fillMaxWidth(),
                        style = DialogButtonStyle.Secondary,
                        enabled = !isLoading && !isOpeningTarget,
                    )
                }

                DialogButton(
                    text = stringResource(Res.string.sideload_update_releases),
                    onClick = { openExternalUrl(IOS_RELEASES_URL, "GitHub releases") },
                    modifier = Modifier.fillMaxWidth(),
                    style = DialogButtonStyle.Secondary,
                    enabled = !isOpeningTarget,
                )
                DialogButton(
                    text = stringResource(Res.string.action_close),
                    onClick = { showChooser = false },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isOpeningTarget,
                )
            }
        }
    }

    return openChooser
}

@Composable
internal actual fun SideloadUpdateBannerHost(
    onUpdateClick: () -> Unit,
    onVisibilityChanged: (Boolean) -> Unit,
) {
    var availableRelease by remember { mutableStateOf<LatestIosRelease?>(null) }

    LaunchedEffect(Unit) {
        val defaults = NSUserDefaults.standardUserDefaults
        AppForegroundMonitor.events().collect { visibility ->
            if (visibility != AppVisibility.Foreground) return@collect

            val now = NSDate().timeIntervalSince1970
            if (now < defaults.doubleForKey(UPDATE_BANNER_NEXT_CHECK_KEY)) return@collect

            try {
                val release = fetchLatestIosRelease()
                defaults.setDouble(
                    now + UPDATE_BANNER_CHECK_INTERVAL_SECONDS,
                    forKey = UPDATE_BANNER_NEXT_CHECK_KEY,
                )
                if (release.isNewerThanInstalled()) {
                    if (defaults.stringForKey(UPDATE_BANNER_ANNOUNCED_TAG_KEY) != release.tag) {
                        defaults.setObject(release.tag, forKey = UPDATE_BANNER_ANNOUNCED_TAG_KEY)
                        availableRelease = release
                    }
                } else {
                    availableRelease = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                defaults.setDouble(
                    now + UPDATE_BANNER_RETRY_INTERVAL_SECONDS,
                    forKey = UPDATE_BANNER_NEXT_CHECK_KEY,
                )
            }
        }
    }

    LaunchedEffect(availableRelease != null) {
        onVisibilityChanged(availableRelease != null)
    }

    AnimatedVisibility(
        visible = availableRelease != null,
        enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
        exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
    ) {
        availableRelease?.let { release ->
            SideloadUpdateBanner(
                release = release,
                onUpdateClick = {
                    availableRelease = null
                    onUpdateClick()
                },
                onDismiss = { availableRelease = null },
            )
        }
    }
}

@Composable
private fun SideloadUpdateBanner(
    release: LatestIosRelease,
    onUpdateClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val dividerColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
    val releaseLabel = "${release.version} (build ${release.buildVersion})"

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(containerColor)
                drawRect(
                    color = dividerColor,
                    topLeft = Offset(0f, size.height - 1.dp.toPx()),
                    size = Size(width = size.width, height = 1.dp.toPx()),
                )
            }
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .padding(horizontal = tokens.spacing.screenHorizontal, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudDownload,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(Res.string.sideload_update_available_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(Res.string.sideload_update_available_message, releaseLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = onUpdateClick,
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Text(stringResource(Res.string.action_update))
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.action_close),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private suspend fun fetchLatestIosRelease(): LatestIosRelease {
    val response = httpRequestRaw(
        method = "GET",
        url = IOS_APP_SOURCE_URL,
        headers = mapOf(
            "Accept" to "application/json",
            "User-Agent" to "Nuvio-iOS",
        ),
        body = "",
        maxResponseBodyBytes = APP_SOURCE_MAX_BYTES,
    )
    check(response.status in 200..299)

    val source = Json.parseToJsonElement(response.body).jsonObject
    val app = source["apps"]?.jsonArray
        ?.map { it.jsonObject }
        ?.firstOrNull { it["bundleIdentifier"]?.jsonPrimitive?.content == "com.nuvio.iptv.app" }
        ?: error("Nuvio was not found in its public app source.")
    val latestVersion = app["versions"]?.jsonArray?.firstOrNull()?.jsonObject
        ?: error("The public app source has no published releases.")
    val version = latestVersion["version"]?.jsonPrimitive?.content
        ?: error("The latest release has no version.")
    val buildVersion = latestVersion["buildVersion"]?.jsonPrimitive?.content
        ?: error("The latest release has no build number.")
    val tag = "ios-v$version-build$buildVersion"
    check(EXPECTED_RELEASE_TAG.matches(tag))
    val downloadUrl = latestVersion["downloadURL"]?.jsonPrimitive?.content
        ?: error("The latest release has no IPA URL.")

    check(EXPECTED_IPA_URL.matches(downloadUrl))
    val downloadTag = downloadUrl.substringAfter("/releases/download/").substringBefore('/')
    check(downloadTag == tag)
    return LatestIosRelease(
        version = version,
        buildVersion = buildVersion,
        tag = tag,
        downloadUrl = downloadUrl,
    )
}
