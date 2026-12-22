package com.nuvio.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.settings.SettingsPage
import com.nuvio.app.features.settings.SettingsScreen
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_auth_sign_in
import nuvio.composeapp.generated.resources.source_setup_title
import nuvio.composeapp.generated.resources.source_setup_description
import org.jetbrains.compose.resources.stringResource

/** A separate settings stack with no route back to browsing until a source exists. */
@Composable
internal fun SourceSetupScreen(onSignIn: (() -> Unit)?) {
    var pages by rememberSaveable { mutableStateOf(listOf(SettingsPage.ContentDiscovery.name)) }
    val page = SettingsPage.valueOf(pages.last())
    fun back() { if (pages.size > 1) pages = pages.dropLast(1) }
    PlatformBackHandler(enabled = true, onBack = ::back)

    Column(Modifier.fillMaxSize().background(MaterialTheme.nuvio.colors.background)) {
        NuvioScreenHeader(
            title = if (pages.size == 1) stringResource(Res.string.source_setup_title) else stringResource(page.titleRes),
            onBack = if (pages.size > 1) ::back else null,
        )
        if (pages.size == 1) {
            Text(
                stringResource(Res.string.source_setup_description),
                color = MaterialTheme.nuvio.colors.textMuted,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (onSignIn != null) TextButton(onClick = onSignIn, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(Res.string.compose_auth_sign_in))
            }
        }
        SettingsScreen(
            modifier = Modifier.fillMaxWidth().weight(1f),
            initialPageName = page.name,
            rootActionsEnabled = false,
            showInternalHeader = false,
            onNavigatePage = { next, _, _ ->
                val target = SettingsPage.entries.firstOrNull { it.name == next }
                if (target != null && (target == SettingsPage.LiveTv || generateSequence(target) { it.parentPage }
                        .any { it == SettingsPage.ContentDiscovery })) {
                    pages = pages + target.name
                }
            },
            onExternalBack = ::back,
        )
    }
}
