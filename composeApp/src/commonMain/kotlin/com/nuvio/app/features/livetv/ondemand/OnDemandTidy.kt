package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.livetv.data.LiveTvDirs
import com.nuvio.app.features.livetv.data.LiveTvFiles
import com.nuvio.app.features.livetv.data.liveTvJson
import com.nuvio.app.features.livetv.data.optInt
import com.nuvio.app.features.livetv.data.optJSONArray
import com.nuvio.app.features.livetv.data.optString
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

internal enum class OnDemandTidyList(val id: String, val path: String) {
    TRENDING("trend", ""), POPULAR("popular", "popular"), TOP_RATED("top", "top_rated")
}

/** TV-compatible portable preference values, rather than provider category ids. */
internal object OnDemandTidyParts {
    const val GENRES = "part:genres"
    const val DIRECTORS = "part:directors"
    fun of(list: OnDemandTidyList) = "part:${list.id}"
}

@Serializable
internal data class OnDemandTidyPick(
    val tmdbId: String?, val title: String, val year: Int? = null,
    val poster: String? = null, val genres: Int = 0,
)

/** An immutable admission snapshot. Never persisted: it includes current provider configuration. */
internal data class OnDemandTidyScope(
    val profile: Int, val version: Int, val kind: VodKind, val playlist: String?,
    val providers: List<PlaylistSource>, val excluded: Set<String>, val categories: List<VodCategory>,
    val settings: LiveTvSettings, val user: LiveUserState, val unlocked: Set<String>,
)

internal data class OnDemandTidyCard(val item: VodItem, val pick: OnDemandTidyPick? = null)
/** Cursor counts SQL rows before policy filtering; rejected rows cannot truncate later pages. */
internal data class OnDemandTidySlice(val items: List<OnDemandTidyCard> = emptyList(), val nextOffset: Int = 0, val exhausted: Boolean = true)
internal data class OnDemandTidyDirector(val id: Int, val name: String, val photo: String?, val items: List<OnDemandTidyCard>)
internal data class OnDemandTidyPage(
    val rows: Map<OnDemandTidyList, List<OnDemandTidyCard>> = emptyMap(),
    val genres: List<String> = emptyList(), val directors: List<OnDemandTidyDirector> = emptyList(),
    val saved: Boolean = false, val loading: Boolean = false,
) {
    val hasCurated: Boolean get() = rows.values.any { it.isNotEmpty() } || genres.isNotEmpty() || directors.isNotEmpty()
}

internal interface OnDemandTidyCatalog {
    fun isCurrent(scope: OnDemandTidyScope): Boolean
    suspend fun inOrder(scope: OnDemandTidyScope, picks: List<OnDemandTidyPick>, limit: Int): List<OnDemandTidyCard>
    suspend fun genres(scope: OnDemandTidyScope): List<String>
    suspend fun genreItems(scope: OnDemandTidyScope, key: String, offset: Int, limit: Int): OnDemandTidySlice
    suspend fun sample(scope: OnDemandTidyScope, limit: Int): List<VodItem>
}

@Serializable
private data class TidySavedList(val at: Long, val picks: List<OnDemandTidyPick>)
@Serializable
private data class TidyPerson(val id: Int, val name: String, val photo: String? = null)
@Serializable
private data class TidyCredits(val at: Long, val directors: List<TidyPerson>)
@Serializable
private data class TidyFilmography(val at: Long, val films: List<OnDemandTidyPick>)
@Serializable
private data class TidySaved(
    val language: String = "", val lists: Map<String, TidySavedList> = emptyMap(),
    val credits: Map<String, TidyCredits> = emptyMap(), val films: Map<String, TidyFilmography> = emptyMap(),
)

/**
 * Foreground, cancellable Tidy session. Only TMDB metadata is cached; provider rows, profile ids,
 * locators and credentials are never written into this cache. There is no owned background scope.
 */
internal class OnDemandTidySource(
    private val catalog: OnDemandTidyCatalog,
    private val request: suspend (String, Map<String, String>) -> String,
    private val readCache: () -> String?,
    private val writeCache: (String) -> Unit,
    private val now: () -> Long = LiveTvClock::nowMs,
    private val language: () -> String = { "en" },
) {
    private val mutex = Mutex()
    private val gate = Semaphore(3)
    private var loaded = false
    private var saved = TidySaved()
    private val attempted = HashMap<String, Long>()
    private val inFlight = HashSet<String>()

    /** Cached provider intersections first; refresh only while a caller is collecting this flow. */
    fun pages(scope: OnDemandTidyScope, hidden: Set<String>): Flow<OnDemandTidyPage> = flow {
        mutex.withLock {
            try {
                load()
                if (!catalog.isCurrent(scope)) return@withLock
                emit(project(scope, hidden, loading = true))
                if (scope.providers.isEmpty()) {
                    emit(project(scope, hidden, loading = false))
                    return@withLock
                }
                val kindPath = if (scope.kind == VodKind.MOVIE) "movie" else "tv"
                for (which in OnDemandTidyList.entries) {
                    if (OnDemandTidyParts.of(which) in hidden || !catalog.isCurrent(scope)) continue
                    val key = listKey(scope.kind, which)
                    val ttl = if (which == OnDemandTidyList.TOP_RATED) DAY else 4 * HOUR
                    if (!due(key, saved.lists[key]?.at, ttl)) continue
                    val picks = withTimeoutOrNull(18_000) {
                        coroutineScope {
                            (1..LIST_PAGES).map { page -> async {
                                val endpoint = if (which == OnDemandTidyList.TRENDING) "trending/$kindPath/week" else "$kindPath/${which.path}"
                                fetch(endpoint, mapOf("page" to "$page"))?.optJSONArray("results")
                                    ?.mapNotNull { it as? JsonObject }?.mapNotNull(::pick).orEmpty()
                            } }.awaitAll().flatten().distinctBy { it.tmdbId }.take(LIST_LIMIT)
                        }
                    }.orEmpty()
                    currentCoroutineContext().ensureActive()
                    if (!catalog.isCurrent(scope)) return@withLock
                    if (picks.isNotEmpty()) {
                        saved = saved.copy(lists = saved.lists + (key to TidySavedList(now(), picks)))
                        save()
                        emit(project(scope, hidden, loading = true))
                    }
                    inFlight -= key
                }
                if (scope.kind == VodKind.MOVIE && OnDemandTidyParts.DIRECTORS !in hidden && catalog.isCurrent(scope)) {
                    refreshDirectors(scope)
                }
                currentCoroutineContext().ensureActive()
                if (catalog.isCurrent(scope)) emit(project(scope, hidden, loading = false))
            } finally {
                // A cancelled or invalidated owner did not finish these attempts. Completed
                // failures retain backoff; interrupted batches can retry on return.
                inFlight.forEach { attempted.remove(it) }
                inFlight.clear()
            }
        }
    }.flowOn(Dispatchers.Default)

    suspend fun genreItems(scope: OnDemandTidyScope, key: String, offset: Int, limit: Int = 60): OnDemandTidySlice =
        if (!catalog.isCurrent(scope)) OnDemandTidySlice() else catalog.genreItems(scope, key, offset.coerceAtLeast(0), limit.coerceIn(1, 60))
            .takeIf { catalog.isCurrent(scope) } ?: OnDemandTidySlice()

    private suspend fun project(scope: OnDemandTidyScope, hidden: Set<String>, loading: Boolean): OnDemandTidyPage {
        if (!catalog.isCurrent(scope)) return OnDemandTidyPage()
        val rows = LinkedHashMap<OnDemandTidyList, List<OnDemandTidyCard>>()
        for (which in OnDemandTidyList.entries) if (OnDemandTidyParts.of(which) !in hidden) {
            val picks = saved.lists[listKey(scope.kind, which)]?.picks.orEmpty()
            rows[which] = catalog.inOrder(scope, picks, ROW_LIMIT)
        }
        val genres = if (OnDemandTidyParts.GENRES in hidden) emptyList() else catalog.genres(scope).filter { it !in hidden }
        val directors = if (scope.kind != VodKind.MOVIE || OnDemandTidyParts.DIRECTORS in hidden) emptyList()
            else directors(scope).filter { "dir${it.id}" !in hidden }
        if (!catalog.isCurrent(scope)) return OnDemandTidyPage()
        val stale = OnDemandTidyList.entries.filter { OnDemandTidyParts.of(it) !in hidden }.any {
            val at = saved.lists[listKey(scope.kind, it)]?.at ?: return@any false
            now() - at > if (it == OnDemandTidyList.TOP_RATED) DAY else 4 * HOUR
        }
        return OnDemandTidyPage(rows, genres, directors, stale, loading)
    }

    private suspend fun refreshDirectors(scope: OnDemandTidyScope) {
        val sample = catalog.sample(scope, 24).mapNotNull { it.tmdbId?.toIntOrNull()?.takeIf { id -> id > 0 } }.distinct()
        val new = sample.asSequence().filter { due("credits:$it", saved.credits["$it"]?.at, 30 * DAY) }.take(12).toList()
        coroutineScope {
            new.map { id -> async {
                val response = fetch("movie/$id/credits") ?: return@async null
                val crew = response.optJSONArray("crew").orEmpty().mapNotNull { it as? JsonObject }
                id to crew.filter { it.optString("job") == "Director" }.mapNotNull { person ->
                    val personId = person.optInt("id").takeIf { it > 0 } ?: return@mapNotNull null
                    val name = person.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    TidyPerson(personId, name, image(person.optString("profile_path")))
                }.distinctBy { it.id }.take(4)
            } }.awaitAll().filterNotNull()
        }.forEach { (id, people) -> saved = saved.copy(credits = saved.credits + ("$id" to TidyCredits(now(), people))) }
        new.forEach { inFlight -= "credits:$it" }
        if (!catalog.isCurrent(scope)) return
        val candidates = sample.flatMap { saved.credits["$it"]?.directors.orEmpty() }.groupingBy { it }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<TidyPerson, Int>> { it.value }.thenBy { it.key.id }).take(8).map { it.key }
        val due = candidates.asSequence().filter { due("films:${it.id}", saved.films["${it.id}"]?.at, 30 * DAY) }.take(6).toList()
        coroutineScope {
            due.map { person -> async {
                val response = fetch("person/${person.id}/movie_credits") ?: return@async null
                val films = response.optJSONArray("crew").orEmpty().mapNotNull { it as? JsonObject }
                    .filter { it.optString("job") == "Director" }.sortedByDescending { it.optString("release_date") }
                    .mapNotNull(::pick).distinctBy { it.tmdbId }.take(300)
                person.id to TidyFilmography(now(), films)
            } }.awaitAll().filterNotNull()
        }.forEach { (id, films) -> saved = saved.copy(films = saved.films + ("$id" to films)) }
        due.forEach { inFlight -= "films:${it.id}" }
        currentCoroutineContext().ensureActive()
        if (catalog.isCurrent(scope)) save()
    }

    private suspend fun directors(scope: OnDemandTidyScope): List<OnDemandTidyDirector> {
        // Rebuild against the current provider sample, not the last profile's favorite directors.
        val sample = catalog.sample(scope, 24).mapNotNull { it.tmdbId }
        val people = sample.flatMap { saved.credits[it]?.directors.orEmpty() }.distinctBy { it.id }.take(24)
        val found = ArrayList<OnDemandTidyDirector>()
        for (person in people) {
            if (!catalog.isCurrent(scope)) return emptyList()
            val films = saved.films["${person.id}"]?.films.orEmpty()
            val owned = catalog.inOrder(scope, films, ROW_LIMIT)
            if (owned.size >= 2) found += OnDemandTidyDirector(person.id, person.name, person.photo, owned)
        }
        return found.sortedWith(compareByDescending<OnDemandTidyDirector> { it.items.size }.thenBy { it.name }).take(12)
    }

    private suspend fun fetch(path: String, params: Map<String, String> = emptyMap()): JsonObject? = gate.withPermit {
        try {
            withTimeoutOrNull(8_000) {
                liveTvJson.parseToJsonElement(request(path, params + ("language" to language().encodeURLParameter()))) as? JsonObject
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private fun pick(value: JsonObject): OnDemandTidyPick? {
        // TMDB's adult bit is independent of the provider's parental category names.
        if (value["adult"]?.toString() == "true") return null
        val id = value.optInt("id").takeIf { it > 0 } ?: return null
        val title = value.optString("title").ifBlank { value.optString("name") }.takeIf { it.isNotBlank() } ?: return null
        val year = value.optString("release_date").ifBlank { value.optString("first_air_date") }.take(4).toIntOrNull()
        val genres = value.optJSONArray("genre_ids").orEmpty().mapNotNull { it.toString().toIntOrNull() }
        return OnDemandTidyPick("$id", title.take(500), year, image(value.optString("poster_path")), OnDemandTidyGenres.fromTmdb(genres))
    }

    private fun due(key: String, at: Long?, ttl: Long): Boolean {
        val time = now()
        if (at != null && at <= time && time - at < ttl) return false
        val attemptedAt = attempted[key]
        if (attemptedAt != null && attemptedAt <= time && time - attemptedAt < HOUR) return false
        if (attempted.size >= 600) attempted.clear()
        attempted[key] = time
        inFlight += key
        return true
    }

    private fun listKey(kind: VodKind, which: OnDemandTidyList) = "${kind.key}:${which.id}"
    private fun load() {
        if (!loaded) {
            loaded = true
            saved = runCatching { readCache()?.takeIf { it.length <= MAX_CACHE }?.let { liveTvJson.decodeFromString<TidySaved>(it) } }.getOrNull() ?: TidySaved()
            saved = bounded(saved)
        }
        if (saved.language != language()) { saved = TidySaved(language = language()); attempted.clear() }
    }

    private fun bounded(cache: TidySaved) = cache.copy(
        lists = cache.lists.entries.take(6).associate { it.key to it.value.copy(picks = it.value.picks.take(LIST_LIMIT)) },
        credits = cache.credits.entries.takeLastSafe(240).associate { it.key to it.value.copy(directors = it.value.directors.take(4)) },
        films = cache.films.entries.takeLastSafe(32).associate { it.key to it.value.copy(films = it.value.films.take(300)) },
    )
    private fun save() {
        saved = bounded(saved)
        runCatching {
            var text = liveTvJson.encodeToString(saved)
            while (text.length > MAX_CACHE && saved.films.isNotEmpty()) {
                saved = saved.copy(films = saved.films.entries.drop(1).associate { it.key to it.value })
                text = liveTvJson.encodeToString(saved)
            }
            if (text.length <= MAX_CACHE) writeCache(text)
        }
    }
    private fun <T> Collection<T>.takeLastSafe(n: Int): List<T> = toList().takeLast(n)
    private fun image(path: String): String? = path.takeIf { it.startsWith('/') && it.length <= 500 }?.let { "https://image.tmdb.org/t/p/w500$it" }

    companion object {
        const val ROW_LIMIT = 60
        const val LIST_PAGES = 5
        const val LIST_LIMIT = 100
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        const val MAX_CACHE = 4_000_000
    }
}

internal object OnDemandTidy {
    val source = OnDemandTidySource(
        catalog = OnDemandRepository.tidyCatalog,
        request = { path, params -> httpGetText(buildTmdbUrl(path, TmdbSettingsRepository.effectiveApiKey(), params)) },
        readCache = {
            if (LiveTvFiles.size(LiveTvDirs.STATE, "on_demand_tidy_v1.json") <= OnDemandTidySource.MAX_CACHE)
                LiveTvFiles.readSmall(LiveTvDirs.STATE, "on_demand_tidy_v1.json") else null
        },
        writeCache = {
            LiveTvFiles.writeSmall(LiveTvDirs.STATE, "on_demand_tidy_v1.json.tmp", it)
            LiveTvFiles.replace(LiveTvDirs.STATE, "on_demand_tidy_v1.json.tmp", "on_demand_tidy_v1.json")
            Unit
        },
        language = { TmdbSettingsRepository.snapshot().language },
    )
}
