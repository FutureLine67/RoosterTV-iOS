package com.nuvio.app.features.updater

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.addons.httpRequestRaw
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.sideload_update_altstore_description
import nuvio.composeapp.generated.resources.sideload_update_available_message
import nuvio.composeapp.generated.resources.sideload_update_browser_unavailable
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

private const val APP_SOURCE_MAX_BYTES = 512 * 1024
private const val UPDATE_BANNER_ANNOUNCED_TAG_KEY = "ios_sideload_update_announced_release_tag"
private const val UPDATE_BANNER_NEXT_CHECK_KEY = "ios_sideload_update_next_check_at"
private const val UPDATE_BANNER_CHECK_INTERVAL_SECONDS = 6 * 60 * 60.0
private const val UPDATE_BANNER_RETRY_INTERVAL_SECONDS = 15 * 60.0
private const val ANDROID_VERSION_CODE_BUILD_SCALE = 100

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
internal actual fun rememberSideloadUpdateAction(autoCheck: Boolean): (() -> Unit)? {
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

    var status by remember { mutableStateOf<String?>(null) }
    var availableVersion by remember { mutableStateOf<String?>(null) }

    // One in-flight request for automatic checks, manual requests and retries.
    fun loadLatestIpa(automatic: Boolean = false) {
        if (isLoading || isOpeningTarget || (automatic && showChooser)) return
        val defaults = NSUserDefaults.standardUserDefaults
        val now = NSDate().timeIntervalSince1970
        if (automatic && now < defaults.doubleForKey(UPDATE_BANNER_NEXT_CHECK_KEY)) return
        if (!automatic) showChooser = true
        ipaUrl = null
        status = null
        availableVersion = null
        unavailableTarget = null
        error = null
        isLoading = true
        scope.launch {
            try {
                val release = fetchLatestIosRelease()
                val newer = release.isNewerThan(AppVersionConfig.VERSION_NAME, currentIosBuildVersion())
                defaults.setDouble(now + UPDATE_BANNER_CHECK_INTERVAL_SECONDS, forKey = UPDATE_BANNER_NEXT_CHECK_KEY)
                if (newer) {
                    ipaUrl = release.downloadUrl
                    availableVersion = release.version
                    if (defaults.stringForKey(UPDATE_BANNER_ANNOUNCED_TAG_KEY) != release.downloadUrl) {
                        defaults.setObject(release.downloadUrl, forKey = UPDATE_BANNER_ANNOUNCED_TAG_KEY)
                        if (automatic) showChooser = true
                    }
                } else {
                    status = "RoosterTV ${AppVersionConfig.VERSION_NAME} is up to date."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                defaults.setDouble(now + UPDATE_BANNER_RETRY_INTERVAL_SECONDS, forKey = UPDATE_BANNER_NEXT_CHECK_KEY)
                error = SideloadUpdateError.IpaUnavailable
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(autoCheck) {
        if (autoCheck) {
            AppForegroundMonitor.events().collect { visibility ->
                if (visibility == AppVisibility.Foreground) loadLatestIpa(automatic = true)
            }
        }
    }
    val openChooser: () -> Unit = {
        if (isLoading) showChooser = true else loadLatestIpa()
    }

    if (showChooser) {
        val canOpenIpa = ipaUrl != null && !isLoading && !isOpeningTarget
        DialogSurface(
            onDismissRequest = { if (!isOpeningTarget) showChooser = false },
            title = stringResource(Res.string.sideload_update_chooser_title),
            message = when {
                status != null -> status.orEmpty()
                availableVersion != null -> stringResource(Res.string.sideload_update_available_message, availableVersion.orEmpty())
                else -> "Check for a newer RoosterTV release."
            },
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

                if (ipaUrl != null) {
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
                }

                if (error == SideloadUpdateError.IpaUnavailable) {
                    DialogButton(
                        text = stringResource(Res.string.sideload_update_retry),
                        onClick = { loadLatestIpa() },
                        modifier = Modifier.fillMaxWidth(),
                        style = DialogButtonStyle.Secondary,
                        enabled = !isLoading && !isOpeningTarget,
                    )
                }

                DialogButton(
                    text = stringResource(Res.string.sideload_update_releases),
                    onClick = { openExternalUrl(APPLE_RELEASES, "GitHub releases") },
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

private suspend fun fetchLatestIosRelease(): AppleRelease {
    val response = httpRequestRaw(
        method = "GET",
        url = APPLE_RELEASE_FEED,
        headers = mapOf(
            "Accept" to "application/json",
            "User-Agent" to "RoosterTV-iOS",
        ),
        body = "",
        maxResponseBodyBytes = APP_SOURCE_MAX_BYTES,
    )
    check(response.status in 200..299)

    val source = Json.parseToJsonElement(response.body).jsonObject
    return validatedAppleRelease(
        tag = source.getValue("version").jsonPrimitive.content,
        url = source.getValue("urls").jsonObject.getValue("installer").jsonPrimitive.content,
    )
}
