package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioPosterCard
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandTidy
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyCard
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyList
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyPage
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyParts
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyScope
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.VodMatch
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSwitchRow
import com.nuvio.app.features.watched.WatchedRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Shared controls retain TV's part and folder keys, while the page uses native touch navigation. */
@Composable
internal fun OnDemandTidyOptionsContent() {
    val user by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    if (!user.vodTidy) return
    Text(stringResource(Res.string.livetv_vod_tidy_show_parts), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.nuvio.colors.textMuted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    val parts = OnDemandTidyList.entries.map { OnDemandTidyParts.of(it) to tidyListLabel(it) } + listOf(
        OnDemandTidyParts.GENRES to Res.string.livetv_vod_tidy_genres,
        OnDemandTidyParts.DIRECTORS to Res.string.livetv_vod_tidy_directors,
    )
    parts.forEach { (id, label) ->
        SettingsGroupDivider(isTablet = false)
        SettingsSwitchRow(title = stringResource(label), description = null, checked = id !in user.vodTidyHidden,
            isTablet = false, onCheckedChange = { on ->
                val current = LiveTvPreferences.currentUserState().vodTidyHidden
                LiveTvPreferences.setVodTidyHidden(if (on) current - id else current + id)
            })
    }
    if (user.vodTidyHidden.any { !it.startsWith("part:") }) {
        SettingsGroupDivider(isTablet = false)
        SettingsNavigationRow(title = stringResource(Res.string.livetv_vod_tidy_restore_folders), description = null,
            isTablet = false, onClick = {
                LiveTvPreferences.setVodTidyHidden(LiveTvPreferences.currentUserState().vodTidyHidden.filterTo(HashSet()) { it.startsWith("part:") })
            })
    }
}

@Composable
internal fun OnDemandTidyContent(
    kind: VodKind, playlist: String?, onItem: (VodItem) -> Unit,
    folder: String?, onFolder: (String?) -> Unit, modifier: Modifier = Modifier,
) {
    val user by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val providers by LiveTvPreferences.playlists.collectAsStateWithLifecycle()
    val unlocked by ParentalControls.unlocked.collectAsStateWithLifecycle()
    val version by OnDemandRepository.version.collectAsStateWithLifecycle()
    val scope by produceState<OnDemandTidyScope?>(null, kind, playlist, profile, version, user, settings, providers, unlocked) {
        value = null
        value = OnDemandRepository.tidyScope(kind, playlist)
    }
    // produceState can retain its old value until the new producer starts. Do not render it.
    val current = scope?.takeIf { OnDemandRepository.tidyCatalog.isCurrent(it) }
    // The open folder is kept by the screen, so switching Movies/Series (or entering the PIN,
    // which rebuilds the scope) keeps it open.
    if (current == null) {
        val open = folder
        if (open != null) {
            PlatformBackHandler(enabled = true) { onFolder(null) }
            Column(modifier) {
                TidyFolderHeader(tidyFolderTitle(open, null), onBack = { onFolder(null) })
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() }
            }
        } else LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { TidyMessage(Res.string.livetv_vod_tidy_loading) }
        }
    } else key(current) {
        OnDemandTidySession(current, onItem, modifier, folder = folder, onFolder = onFolder)
    }
}

@Composable
private fun TidyFolderHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.action_back)) }
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Which of Movies/Series an open Tidy folder has, so the screen only offers the switch when
 * both exist: directors are movies only; a genre needs titles of that kind in the picked playlists.
 */
internal suspend fun tidyFolderKinds(folder: String, playlist: String?): Set<VodKind> = when {
    folder.startsWith("dir") -> setOf(VodKind.MOVIE)
    folder.startsWith("genre:") -> folder.removePrefix("genre:").let { key ->
        VodKind.entries.filterTo(HashSet()) { k ->
            runCatching { key in OnDemandRepository.tidyCatalog.genres(OnDemandRepository.tidyScope(k, playlist)) }.getOrDefault(false)
        }
    }
    else -> VodKind.entries.toSet()
}

/** Folder page title; [directorName] is only known once the page has loaded. */
@Composable
private fun tidyFolderTitle(id: String, directorName: String?): String {
    val list = OnDemandTidyList.entries.firstOrNull { "list:${it.id}" == id }
    return when {
        list != null -> stringResource(tidyListLabel(list))
        id.startsWith("genre:") -> stringResource(tidyGenreLabel(id.removePrefix("genre:")))
        else -> directorName.orEmpty()
    }
}

@Composable
private fun OnDemandTidySession(
    scope: OnDemandTidyScope, onItem: (VodItem) -> Unit, modifier: Modifier,
    folder: String?, onFolder: (String?) -> Unit,
) {
    var page by remember { mutableStateOf(OnDemandTidyPage(loading = true)) }
    val indexedGenres = rememberOnDemandGenreIndex(scope, page.genres)
    val adultLocked = OnDemandRepository.tidyAdultLocked(scope)
    var askPin by remember { mutableStateOf(false) }
    if (askPin) {
        ParentalPinDialog(
            title = stringResource(Res.string.livetv_vod_tidy_adult) + " " + stringResource(Res.string.livetv_parental_is_locked),
            onDismiss = { askPin = false },
            onPin = { pin ->
                val ok = ParentalControls.checkPin(pin, scope.settings)
                if (ok) {
                    // Opens once the unlock rebuilds the scope (until then it still reads as locked).
                    onFolder("genre:${OnDemandRepository.TIDY_ADULT}")
                    ParentalControls.unlock(ParentalControls.ADULT_ON_DEMAND, pin, scope.settings)
                }
                ok
            },
        )
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(scope, lifecycle, indexedGenres.revision) {
        collectOnDemandTidyWhileStarted(lifecycle, OnDemandTidy.source, scope,
            onPage = { page = it }, onFailure = { page = page.copy(loading = false) })
    }
    val openItem: (VodItem) -> Unit = { if (OnDemandRepository.tidyCatalog.isCurrent(scope)) onItem(it) }
    val id = folder?.takeIf { !(adultLocked && it == "genre:${OnDemandRepository.TIDY_ADULT}") }
    PlatformBackHandler(enabled = id != null) { onFolder(null) }
    if (id != null) {
        val list = OnDemandTidyList.entries.firstOrNull { "list:${it.id}" == id }
        val director = page.directors.firstOrNull { "dir${it.id}" == id }
        val genre = id.takeIf { it.startsWith("genre:") }?.removePrefix("genre:")
        Column(modifier) {
            TidyFolderHeader(tidyFolderTitle(id, director?.name), onBack = { onFolder(null) })
            when {
                genre != null -> key(scope, genre, indexedGenres.revision) { TidyGenreGrid(scope, genre, openItem, Modifier.weight(1f)) }
                list != null -> page.rows[list].orEmpty().let { TidyGrid(it, openItem, Modifier.weight(1f), loading = page.loading && it.isEmpty()) }
                director != null -> TidyGrid(director.items, openItem, Modifier.weight(1f))
                // A director's folder waits for the page that knows their films.
                else -> TidyGrid(emptyList(), openItem, Modifier.weight(1f), loading = page.loading)
            }
        }
        return
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = nuvioSafeBottomPadding(16.dp))) {
        if (page.loading) item(key = "tidy:loading") { TidyMessage(Res.string.livetv_vod_tidy_loading) }
        if (page.saved) item(key = "tidy:cached") { TidyMessage(Res.string.livetv_vod_tidy_cached) }
        // Nothing to tidy (no network or no matches): say so and offer the normal group rows.
        if (!page.loading && !page.hasCurated && indexedGenres.genres.isEmpty()) item(key = "tidy:empty") {
            Column {
                TidyMessage(Res.string.livetv_vod_tidy_empty)
                TextButton(onClick = { LiveTvPreferences.setVodTidy(false) }, modifier = Modifier.padding(horizontal = 4.dp)) {
                    Text(stringResource(Res.string.livetv_vod_tidy_turn_off))
                }
            }
        }
        OnDemandTidyList.entries.forEach { which ->
            val cards = page.rows[which].orEmpty()
            if (cards.isNotEmpty()) item(key = "tidy:${which.id}") {
                NuvioShelfSection(title = stringResource(tidyListLabel(which)), entries = cards.take(24),
                    headerHorizontalPadding = 16.dp, rowContentPadding = PaddingValues(horizontal = 16.dp),
                    onViewAllClick = { onFolder("list:${which.id}") }, key = { it.item.uid }) { TidyPoster(it, openItem) }
            }
        }
        if (indexedGenres.genres.isNotEmpty()) item(key = "tidy:genres") {
            NuvioShelfSection(title = stringResource(Res.string.livetv_vod_tidy_genres), entries = indexedGenres.genres,
                headerHorizontalPadding = 16.dp, rowContentPadding = PaddingValues(horizontal = 16.dp), key = { it }) { genre ->
                val adult = genre == OnDemandRepository.TIDY_ADULT
                TidyFolder(stringResource(tidyGenreLabel(genre)), null,
                    onClick = { if (adult && adultLocked) askPin = true else onFolder("genre:$genre") },
                    onHide = { hideTidyFolder(scope, genre) }, locked = adult && adultLocked)
            }
        }
        if (page.directors.isNotEmpty()) item(key = "tidy:directors") {
            NuvioShelfSection(title = stringResource(Res.string.livetv_vod_tidy_directors), entries = page.directors,
                headerHorizontalPadding = 16.dp, rowContentPadding = PaddingValues(horizontal = 16.dp), key = { it.id }) { director ->
                TidyFolder(director.name, director.photo, { onFolder("dir${director.id}") }, { hideTidyFolder(scope, "dir${director.id}") })
            }
        }
    }
}

private fun hideTidyFolder(scope: OnDemandTidyScope, id: String) {
    if (OnDemandRepository.tidyCatalog.isCurrent(scope)) LiveTvPreferences.setVodTidyHidden(scope.user.vodTidyHidden + id)
}

@Composable
private fun TidyMessage(resource: StringResource) {
    Text(stringResource(resource), color = MaterialTheme.nuvio.colors.textMuted, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TidyFolder(title: String, image: String?, onClick: () -> Unit, onHide: () -> Unit, locked: Boolean = false) {
    val tokens = MaterialTheme.nuvio
    Column(Modifier.width(144.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(NuvioTokens.Radius.md))
            .background(tokens.colors.surface).combinedClickable(onClick = onClick, onLongClick = onHide), contentAlignment = Alignment.Center) {
            if (image != null) AsyncImage(model = image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(if (locked) Icons.Filled.Lock else Icons.Filled.Folder, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(32.dp))
        }
        Text(title, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Default Tidy uses cached metadata; only the explicit addon source owns visible-title work. */
@Composable
private fun TidyPoster(card: OnDemandTidyCard, onItem: (VodItem) -> Unit, modifier: Modifier = Modifier) {
    val watched by WatchedRepository.uiState.collectAsStateWithLifecycle()
    val pick = card.pick
    val match = pick?.let { VodMatch(it.poster.orEmpty(), it.title, it.tmdbId, 0) }
    val artwork = rememberTidyArtworkCard(card.item, match)
    val isWatched = remember(card.item, match, watched.watchedKeys) { OnDemandPlayback.isWatched(card.item, match) }
    NuvioPosterCard(title = artwork.match?.title ?: pick?.title ?: card.item.displayTitle,
        imageUrl = artwork.match?.poster?.takeIf { it.isNotBlank() } ?: card.item.icon,
        fallbackImageUrl = card.item.icon, detailLine = card.item.year?.toString(), modifier = modifier.then(artwork.modifier),
        isWatched = isWatched, onClick = { onItem(card.item) }, onLongClick = { onItem(card.item) })
}

@Composable
private fun TidyGrid(cards: List<OnDemandTidyCard>, onItem: (VodItem) -> Unit, modifier: Modifier, loading: Boolean = false,
    state: androidx.compose.foundation.lazy.grid.LazyGridState = rememberLazyGridState(), onLoadMore: (() -> Unit)? = null) {
    LazyVerticalGrid(columns = GridCells.Adaptive(100.dp), state = state, modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = nuvioSafeBottomPadding(24.dp)),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items(cards.size, key = { cards[it].item.uid }) { TidyPoster(cards[it], onItem, Modifier.fillMaxWidth()) }
        if (cards.isEmpty() && !loading) item(span = { GridItemSpan(maxLineSpan) }) { TidyMessage(Res.string.livetv_no_results) }
        if (loading) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() } }
        if (onLoadMore != null) item(span = { GridItemSpan(maxLineSpan) }) {
            TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.details_show_more)) }
        }
    }
}

@Composable
private fun TidyGenreGrid(scope: OnDemandTidyScope, genre: String, onItem: (VodItem) -> Unit, modifier: Modifier) {
    var cards by remember { mutableStateOf(emptyList<OnDemandTidyCard>()) }
    var offset by remember { mutableStateOf(0) }
    var nextOffset by remember { mutableStateOf(0) }
    var canAutoAdvance by remember { mutableStateOf(false) }
    var exhausted by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    val state = rememberLazyGridState()
    val nearEnd by remember { derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= cards.size - 12 } }
    LaunchedEffect(offset) {
        loading = true
        try {
            val page = OnDemandTidy.source.genreItems(scope, genre, offset)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            cards = (cards + page.items).distinctBy { it.item.uid }
            nextOffset = page.nextOffset
            exhausted = page.exhausted
            canAutoAdvance = page.items.isNotEmpty()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { exhausted = true }
        finally { loading = false }
    }
    LaunchedEffect(nearEnd, loading, cards.size, nextOffset) {
        if (nearEnd && !loading && !exhausted && canAutoAdvance) offset = nextOffset
    }
    // An entirely rejected legacy page needs an explicit next-page action, so filtering can
    // never cause an automatic walk through a whole catalog while an empty grid is visible.
    TidyGrid(cards, onItem, modifier, loading, state,
        onLoadMore = if (!loading && !exhausted && !canAutoAdvance) ({ offset = nextOffset }) else null)
}

private fun tidyListLabel(which: OnDemandTidyList): StringResource = when (which) {
    OnDemandTidyList.TRENDING -> Res.string.livetv_vod_tidy_trending
    OnDemandTidyList.POPULAR -> Res.string.livetv_vod_tidy_popular
    OnDemandTidyList.TOP_RATED -> Res.string.livetv_vod_tidy_top_rated
}

private fun tidyGenreLabel(key: String): StringResource = when (key) {
    "action" -> Res.string.livetv_vod_tidy_genre_action
    "animation" -> Res.string.livetv_vod_tidy_genre_animation
    "comedy" -> Res.string.livetv_vod_tidy_genre_comedy
    "crime" -> Res.string.livetv_vod_tidy_genre_crime
    "documentary" -> Res.string.livetv_vod_tidy_genre_documentary
    "drama" -> Res.string.livetv_vod_tidy_genre_drama
    "family" -> Res.string.livetv_vod_tidy_genre_family
    "fantasy" -> Res.string.livetv_vod_tidy_genre_fantasy
    "scifi" -> Res.string.livetv_vod_tidy_genre_scifi
    "horror" -> Res.string.livetv_vod_tidy_genre_horror
    "mystery" -> Res.string.livetv_vod_tidy_genre_mystery
    "thriller" -> Res.string.livetv_vod_tidy_genre_thriller
    "romance" -> Res.string.livetv_vod_tidy_genre_romance
    "history" -> Res.string.livetv_vod_tidy_genre_history
    "western" -> Res.string.livetv_vod_tidy_genre_western
    "music" -> Res.string.livetv_vod_tidy_genre_music
    "reality" -> Res.string.livetv_vod_tidy_genre_reality
    OnDemandRepository.TIDY_ADULT -> Res.string.livetv_vod_tidy_adult
    else -> Res.string.livetv_vod_tidy_other
}
