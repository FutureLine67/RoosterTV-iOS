package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.record.RecordingOptimizationPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

internal data class OnDemandIndexedGenres(val genres: List<String>, val revision: Long)
private class OnDemandGenreOwner { var present = true }

/** Only visible Tidy owns local adult-index repairs; public genre work also requires its section. */
@Composable
internal fun rememberOnDemandGenreIndex(scope: OnDemandTidyScope, fallback: List<String>): OnDemandIndexedGenres {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalScreenActive.current
    val genresEnabled = OnDemandTidyParts.GENRES !in scope.user.vodTidyHidden
    val currentActive by rememberUpdatedState(active)
    val owner = remember(scope) { OnDemandGenreOwner() }
    DisposableEffect(owner) { onDispose { owner.present = false } }
    fun current() = owner.present && currentActive && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        OnDemandRepository.tidyCatalog.isCurrent(scope)
    val revision by OnDemandGenreIndex.updates.collectAsStateWithLifecycle()
    LaunchedEffect(scope, lifecycle, active, genresEnabled) {
        if (!active || !OnDemandGenreIndexPlatform.available) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(VideoPlaying.open, RecordingOptimizationPlatform.foreground) { video, foreground -> video == 0 && foreground }
                .collectLatest { idle ->
                    if (idle && current()) try { OnDemandGenreIndex.ensure(scope, ::current, includeGenres = genresEnabled) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Provider and previously indexed genres remain usable. */ }
                }
        }
    }
    val genres by produceState<List<String>?>(null, scope, revision, fallback, active) {
        if (!active || !genresEnabled || revision == 0L) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (current()) {
                val found = OnDemandRepository.tidyCatalog.genres(scope).filter { it !in scope.user.vodTidyHidden }
                if (current()) value = found
            }
        }
    }
    return OnDemandIndexedGenres(if (active && genresEnabled) genres ?: fallback else emptyList(), revision)
}
