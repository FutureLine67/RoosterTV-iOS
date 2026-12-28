package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.sports.SportsWatchController
import com.nuvio.app.features.livetv.sports.SportsAddonSource
import com.nuvio.app.features.profiles.ProfileRepository
import com.roostertv.local.*
import io.github.jan.supabase.auth.auth

@Composable
internal fun LocalTvPage(onPlay: (com.nuvio.app.features.livetv.model.LiveChannel, String?) -> Unit, modifier: Modifier, back: () -> Unit) {
    com.nuvio.app.core.ui.PlatformBackHandler(enabled = true) { back() }
    val state by ProfileRepository.state.collectAsState()
    val profile = state.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId
    val access = remember(profile) { SportsWatchController(profile) }
    DisposableEffect(access) { onDispose { access.close() } }
    LaunchedEffect(profile) {
        com.nuvio.app.features.livetv.sync.LiveTvCloudSync.syncNow()
        LiveTvRepository.ensureLoaded()
    }
    val channels by access.allowedLocalChannels.collectAsState()
    val programs by LiveTvRepository.programs.collectAsState()
    val feeds = remember(channels) { channels.filter { it.sourceId != SportsAddonSource.SOURCE_ID }.map {
        Feed(it, it.name, it.logo, listOfNotNull(it.tvgId, it.tvgName, it.group).joinToString(" "))
    } }
    LocalPanel(profile, feeds,
        request = { zip -> loadLocal(profile, zip, SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken) },
        guideNow = { channel, now ->
            val list = programs[channel.key].orEmpty()
            listOfNotNull(
                list.firstOrNull { it.isLive(now) }?.title?.let { "Now $it" },
                list.firstOrNull { it.startMs > now }?.title?.let { "Next $it" },
            ).joinToString(" · ").takeIf { it.isNotBlank() }
        },
        play = { if (access.mayPlayLocal(it)) onPlay(it, null) }, modifier = modifier, back = back)
}
