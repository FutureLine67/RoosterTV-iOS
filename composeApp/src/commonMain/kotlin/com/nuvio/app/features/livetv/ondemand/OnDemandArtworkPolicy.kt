package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.home.MetaPreview
import kotlin.math.abs

internal enum class OnDemandArtworkSource {
    TMDB, ADDONS, PROVIDER;

    companion object {
        fun of(value: String?): OnDemandArtworkSource = entries.firstOrNull { it.name == value } ?: TMDB
    }
}

/** An addon result supplies artwork; its arbitrary metadata ID never becomes a playback TMDB ID. */
internal data class OnDemandArtworkIdentity(val match: VodMatch?, val imdbId: String? = null, val manual: Boolean = false)

internal object OnDemandArtworkPolicy {
    private val imdbPattern = Regex("tt[0-9]+")
    fun image(value: String?): String? = value?.takeIf {
        it.length <= 4096 && (it.startsWith("https://", true) || it.startsWith("http://", true))
    }

    fun choose(item: VodItem, identity: OnDemandArtworkIdentity, candidates: List<MetaPreview>): MetaPreview? {
        val type = if (item.kind == VodKind.MOVIE) setOf("movie") else setOf("series", "tv")
        val possible = candidates.filter { it.type in type && image(it.poster) != null }
            .distinctBy { "${it.type}:${it.id}" }
        val imdb = identity.imdbId?.takeIf(imdbPattern::matches)
        val tmdb = identity.match?.tmdbId ?: item.tmdbId
        if (imdb != null) possible.firstOrNull { it.id.removePrefix("imdb:") == imdb }?.let { return it }
        if (tmdb != null) possible.firstOrNull { it.id == "tmdb:$tmdb" }?.let { return it }
        val wanted = VodTitles.normalize(item.displayTitle)
        val year = item.year ?: VodTitles.yearInTitle(item.name)
        val exact = possible.filter { candidate ->
            val candidateImdb = candidate.id.removePrefix("imdb:").takeIf(imdbPattern::matches)
            val explicitTmdb = candidate.id.removePrefix("tmdb:").takeIf { candidate.id.startsWith("tmdb:") }
            (imdb == null || candidateImdb == null || candidateImdb == imdb) &&
                (tmdb == null || explicitTmdb == null || explicitTmdb == tmdb) &&
                VodTitles.normalize(candidate.name) == wanted &&
                (year == null || VodTitles.yearOf(candidate.releaseInfo.orEmpty())?.let { abs(it - year) <= 1 } == true)
        }
        if (exact.size == 1) return exact.single()
        return year?.let { wantedYear -> exact.singleOrNull { VodTitles.yearOf(it.releaseInfo.orEmpty()) == wantedYear } }
    }

    fun overlay(item: VodItem, identity: OnDemandArtworkIdentity, meta: MetaPreview, now: Long): VodMatch = VodMatch(
        poster = image(meta.poster).orEmpty(),
        title = meta.name.take(500).ifBlank { identity.match?.title ?: item.displayTitle },
        // The existing identity, or an authoritative provider id, survives changing artwork source.
        tmdbId = identity.match?.tmdbId ?: item.tmdbId?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true },
        checkedMs = now,
    )
}
