package com.nuvio.app.features.livetv.ondemand

/**
 * On-device index of every provider's movies and series, the TV app's OnDemandDatabase. Providers
 * can list 100,000+ titles, far too many to keep in memory, so they live in a small SQLite
 * database and are read a page at a time.
 *
 * Tables (as the TV app's "livetv_on_demand.db", plus [VodItem.url] for M3U entries):
 *  - items(pl, kind, id, name, norm, icon, cat, ext, tmdb, year, rating, added, genre, h, url)
 *  - categories(pl, kind, id, name, position)
 *  - posters(uid, poster, checked, title, tmdb): posters found for titles, remembered between starts
 *  - prefixes(pl, prefix): each provider's learned title tags
 *  - langs(k, lang, checked): each title's original language ("Hide Non-English Titles"); items.fl
 *    marks titles in another language (1 for sure, 2 a guess from a language group or label)
 */
internal data class OnDemandAdultProgress(val done: Boolean, val changed: Int = 0)

internal expect object OnDemandStore {
    /**
     * Brings one provider's catalog of [kind] up to date in a single transaction: only titles that
     * are new or changed are written, titles the provider no longer lists are removed. Returns
     * how many titles the provider listed.
     */
    fun replace(playlistId: String, kind: VodKind, categories: List<Pair<String, String>>, items: Sequence<VodItem>, publication: ((() -> Unit) -> Unit)? = null): Int

    /** Drops every provider not in [keepPlaylistIds]; returns the ones it dropped. */
    fun removeExcept(keepPlaylistIds: Set<String>): Set<String>

    fun hasAny(): Boolean

    fun count(kind: VodKind): Int

    /** A provider's categories that have titles in them, in the provider's order. */
    fun categories(kind: VodKind): List<VodCategory>

    /** A page of titles: in one category, or across all of [kind] (hidden categories left out). */
    fun items(kind: VodKind, category: VodCategory?, excludeCategories: Set<String>, limit: Int, offset: Int, sort: VodSort, merge: Boolean, seed: Long = 1L): List<VodItem>

    /** Titles matching [text]: those starting with it first, then those with every word anywhere in the name. */
    fun search(kind: VodKind, text: String, excludeCategories: Set<String>, limit: Int, sort: VodSort, merge: Boolean, seed: Long = 1L): List<VodItem>

    /** Every title of [kind] the provider matched to this TMDB id. */
    fun byTmdb(kind: VodKind, tmdbId: String): List<VodItem>

    /** Every title of [kind] whose name reads the same as [title] (same as the TV's byTitle). */
    fun byTitle(kind: VodKind, title: String): List<VodItem>
    fun byTitleVariants(kind: VodKind, normalizedTitle: String): List<VodItem>

    /** Bounded, indexed provider intersections for Tidy; never reads the whole catalog into Kotlin. */
    fun tidyInOrder(kind: VodKind, picks: List<OnDemandTidyPick>, providers: Set<String>, excluded: Set<String>, limit: Int): List<Pair<Int, VodItem>>
    fun tidyGenreKeys(kind: VodKind, providers: Set<String>, excluded: Set<String>): Set<Int>
    fun tidyGenreItems(kind: VodKind, bit: Int, providers: Set<String>, excluded: Set<String>, offset: Int, limit: Int): List<VodItem>
    fun tidyMovieSample(providers: Set<String>, excluded: Set<String>, limit: Int): List<VodItem>
    /** A page of titles marked adult (Tidy's Adult folder), newest first, one card per title. */
    fun tidyAdultItems(kind: VodKind, providers: Set<String>, excluded: Set<String>, offset: Int, limit: Int): List<VodItem>
    fun tidyHasAdult(kind: VodKind, providers: Set<String>, excluded: Set<String>): Boolean
    /** Adds known TMDB genre bits to already-indexed provider copies of this id. */
    fun cacheTidyGenres(kind: VodKind, tmdbId: String, bits: Int)

    /** Current metadata plus exact regular-TMDB provenance; no remote lookup. */
    fun isAdult(item: VodItem): Boolean
    /** At most 512 current visible-provider rows, transactionally checked off the UI thread. */
    suspend fun refreshAdultMarks(scope: OnDemandTidyScope, current: () -> Boolean): OnDemandAdultProgress

    /** Every copy of a title: same TMDB id, or same name and year (other quality, other provider). */
    fun versions(item: VodItem): List<VodItem>

    fun categoryNames(playlistId: String, kind: VodKind): Map<String, String>

    fun item(playlistId: String, kind: VodKind, id: String): VodItem?

    /** Works out this provider's title tags from its catalog and stores them; returns every provider's tags. */
    fun learnPrefixes(playlistId: String): Set<String>

    fun hasLearnedPrefixes(playlistId: String): Boolean

    /** Every provider's learned tags, lower case. */
    fun loadPrefixes(): Set<String>

    fun cachedMatch(uid: String): VodMatch?

    fun cacheMatch(uid: String, match: VodMatch)

    /** Gives space left empty by removed titles back to the system when there's a lot of it. */
    fun compact()

    /** "Hide Non-English Titles": while on, [categories], [items] and [search] leave marked titles out. */
    fun setHideForeign(on: Boolean)

    /**
     * Marks one provider's titles in another language: from saved languages, its group names
     * ("FR | Films", "Bollywood") and its own title labels ("DE - …"). Run after every import.
     */
    fun markForeign(playlistId: String)

    /** Every provider's titles, as [markForeign]. */
    fun markForeignAll()

    /** Titles with no language answer yet (or none for a month), guesses first, then the newest; one per title. */
    fun needingLanguage(limit: Int, retryBefore: Long): List<VodItem>

    /** Which of these language keys already have an answer ("" counts only if recent). */
    fun knownLanguages(keys: Collection<String>, retryBefore: Long): Set<String>

    /** Saves original languages and marks (or, for English, unmarks) every copy; returns how many titles changed. */
    fun saveLanguages(found: Map<String, String>): Int
}
