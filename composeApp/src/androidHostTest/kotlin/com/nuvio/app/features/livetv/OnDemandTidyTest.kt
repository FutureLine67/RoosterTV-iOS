package com.nuvio.app.features.livetv

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.ui.collectOnDemandTidyWhileStarted
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Real production catalog SQL and Tidy flow; only the metadata HTTP boundary is substituted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnDemandTidyTest {
    @get:Rule val temporary = TemporaryFolder()
    private var previous: SQLiteOpenHelper? = null
    private var previousForeign = false
    private lateinit var context: Context
    private val helperField get() = OnDemandStore.javaClass.getDeclaredField("helper").apply { isAccessible = true }
    private val profile = MutableStateFlow(1)
    private var user = LiveUserState(vodTidy = true)
    private var settings = LiveTvSettings()
    private var providers = listOf(PlaylistSource("provider", "Private provider", "https://example.invalid/private-secret", importVod = true))

    @Before fun setup() {
        val databases = temporary.newFolder("databases")
        context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): File = File(databases, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                openOrCreateDatabase(name, mode, factory, null)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        }
        previous = helperField.get(OnDemandStore) as? SQLiteOpenHelper
        previousForeign = OnDemandStore.javaClass.getDeclaredField("hideForeign").apply { isAccessible = true }.getBoolean(OnDemandStore)
        val constructor = OnDemandStore.javaClass.declaredClasses.single { it.simpleName == "Helper" }
            .getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
        helperField.set(OnDemandStore, constructor.newInstance(context))
        OnDemandStore.setHideForeign(false)
        ParentalControls.relock()
        mockkObject(LiveTvPreferences)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.currentUserState() } answers { user }
        every { LiveTvPreferences.currentSettings() } answers { settings }
        every { LiveTvPreferences.currentPlaylists() } answers { providers }
    }

    @After fun cleanup() {
        unmockkObject(LiveTvPreferences)
        ParentalControls.relock()
        (helperField.get(OnDemandStore) as? SQLiteOpenHelper)?.close()
        helperField.set(OnDemandStore, previous)
        OnDemandStore.setHideForeign(previousForeign)
    }

    private fun movie(id: String, title: String = "Film $id", category: String = "films", tmdb: String? = id,
        year: Int? = 2020, provider: String = "provider", genre: String? = null) =
        VodItem(provider, VodKind.MOVIE, id, title, null, category, "mp4", tmdb, year, null, id.toLongOrNull() ?: 0, genre)

    private fun save(rows: List<VodItem>, provider: String = "provider", categories: List<Pair<String, String>> = listOf("films" to "Films")) {
        OnDemandStore.replace(provider, VodKind.MOVIE, categories, rows.asSequence())
    }

    private suspend fun refreshAdult(scope: OnDemandTidyScope) {
        while (!OnDemandStore.refreshAdultMarks(scope) { OnDemandRepository.tidyCatalog.isCurrent(scope) }.done) Unit
    }
    private fun adultValue(id: String): Int = OnDemandStore.genreIndexDb().rawQuery("SELECT ad FROM items WHERE id=?", arrayOf(id)).use {
        check(it.moveToFirst()); it.getInt(0)
    }
    private fun regularProofs(id: String): Long = OnDemandStore.genreIndexDb().compileStatement(
        "SELECT COUNT(*) FROM tidy_genres WHERE id='$id' AND bit=${OnDemandAdultSql.REGULAR_PROOF_BIT} AND origin=1").use { it.simpleQueryForLong() }

    @Test fun oldFalseAdultLabelsReclassifyWhileExplicitLocksAndRealAdultTitlesRemain() = runBlocking {
        settings = settings.copy(parentalPin = "1234")
        val archer = movie("1", "Archer", "animation", genre = "Adult Animation")
        val education = movie("2", "Sex Education", genre = "Drama")
        val explicit = movie("3", "XXX original", genre = "Adult")
        save(listOf(archer, education, explicit), categories = listOf("films" to "Films", "animation" to "Adult Animation"))
        OnDemandStore.genreIndexDb().execSQL("UPDATE items SET ad=1") // Existing pre-fix derived index.
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        refreshAdult(scope)
        assertEquals(0, adultValue("1")); assertEquals(0, adultValue("2")); assertEquals(1, adultValue("3"))
        assertFalse(OnDemandRepository.isAdult(archer)); assertFalse(OnDemandRepository.isAdult(education))
        assertTrue(OnDemandRepository.isAdult(explicit))
        user = user.copy(lockedGroups = setOf("vod:movie:provider:animation"))
        val locked = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        assertTrue("movie:provider:animation" in locked.excluded)
        assertTrue(OnDemandRepository.tidyCatalog.inOrder(locked, listOf(OnDemandTidyPick("1", "Archer")), 10).isEmpty())
    }

    @Test fun exactRegularProofRecoversAdultCategoryAndNeverLeaksAsAGenreOrOther() = runBlocking {
        val regular = movie("1", "XXX", "adult", tmdb = "42", genre = "Comedy")
        save(listOf(regular), categories = listOf("adult" to "Adult"))
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val bit = OnDemandTidyGenres.byKey("comedy")!!.bit
        val db = OnDemandStore.genreIndexDb()
        assertTrue(OnDemandRepository.isAdult(regular))
        assertEquals(1, OnDemandGenreSql(db).replace(scope, 1, sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "42", 1 shl bit)), { true }, minRows = 1))
        refreshAdult(scope)
        assertEquals(1L, regularProofs("1")); assertFalse(OnDemandRepository.isAdult(regular))
        db.rawQuery("SELECT origin FROM tidy_genres WHERE id='1' AND bit=?", arrayOf(bit.toString())).use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0), "Identical provider genre provenance survives")
        }
        assertEquals(setOf(bit), OnDemandStore.tidyGenreKeys(VodKind.MOVIE, setOf("provider"), emptySet()))
        assertEquals(listOf("1"), OnDemandStore.tidyGenreItems(VodKind.MOVIE, bit, setOf("provider"), emptySet(), 0, 60).map { it.id })
        assertTrue(OnDemandStore.tidyGenreItems(VodKind.MOVIE, -1, setOf("provider"), emptySet(), 0, 60).isEmpty())
        assertTrue(OnDemandStore.tidyGenreItems(VodKind.MOVIE, OnDemandAdultSql.REGULAR_PROOF_BIT, setOf("provider"), emptySet(), 0, 60).isEmpty())
        assertEquals(listOf("1"), OnDemandStore.tidyMovieSample(setOf("provider"), emptySet(), 24).map { it.id })
    }

    @Test fun cancelledFeedAndSourceReplacementCannotKeepAStaleRegularProof() = runBlocking {
        val regular = movie("1", "XXX", "adult", tmdb = "42")
        save(listOf(regular), categories = listOf("adult" to "Adult"))
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val sql = OnDemandGenreSql(OnDemandStore.genreIndexDb())
        sql.replace(scope, 1, sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "42", 1)), { true }, minRows = 1)
        var current = true
        val canceled = sequence { yield(OnDemandGenreRow(VodKind.MOVIE, "99", 1)); current = false }
        assertFailsWith<kotlinx.coroutines.CancellationException> { sql.replace(scope, 2, canceled, { current }, minRows = 1) }
        assertEquals(1L, regularProofs("1")); assertTrue(sql.applied(scope, 1)); assertFalse(sql.applied(scope, 2))
        sql.replace(scope, 2, sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "99", 1)), { true }, minRows = 1)
        refreshAdult(scope)
        assertEquals(0L, regularProofs("1")); assertTrue(OnDemandRepository.isAdult(regular)); assertEquals(1, adultValue("1"))
        sql.replace(scope, 3, sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "42", 1)), { true }, minRows = 1)
        val sourceReplacement = regular.copy(url = "https://replacement.example.invalid/owned.mp4")
        save(listOf(sourceReplacement), categories = listOf("adult" to "Adult"))
        assertEquals(0L, regularProofs("1")); assertTrue(OnDemandRepository.isAdult(sourceReplacement))
        save(listOf(regular.copy(tmdbId = "99")), categories = listOf("adult" to "Adult"))
        assertEquals(0L, regularProofs("1")); assertTrue(OnDemandRepository.isAdult(regular.copy(tmdbId = "99")))
        assertTrue(OnDemandRepository.isAdult(regular), "A captured item cannot adopt replacement metadata")
    }

    @Test fun exactRegularIdentityWithUnmappedGenresKeepsProviderFallbackAndNeverBecomesAFolder() = runBlocking {
        val regular = movie("1", "XXX", "drama", tmdb = "42")
        save(listOf(regular), categories = listOf("drama" to "Adult Drama"))
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val rows = sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "42", 0), OnDemandGenreRow(VodKind.MOVIE, "99", 1))
        assertEquals(1, OnDemandGenreSql(OnDemandStore.genreIndexDb()).replace(scope, 1, rows, { true }, minRows = 1))
        refreshAdult(scope)
        assertEquals(1L, regularProofs("1")); assertFalse(OnDemandRepository.isAdult(regular))
        val drama = OnDemandTidyGenres.byKey("drama")!!.bit
        assertEquals(setOf(drama), OnDemandStore.tidyGenreKeys(VodKind.MOVIE, setOf("provider"), emptySet()))
        assertEquals(listOf("1"), OnDemandStore.tidyGenreItems(VodKind.MOVIE, drama, setOf("provider"), emptySet(), 0, 60).map { it.id })
    }

    @Test fun adultReindexUsesBoundedResumableTransactionsAndRollsBackRevocation() = runBlocking {
        save((1..3).map { movie("$it", "Sex Education $it", genre = "Drama") })
        val db = OnDemandStore.genreIndexDb(); db.execSQL("UPDATE items SET ad=1")
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val index = OnDemandAdultSql(db)
        var checks = 0
        assertFailsWith<kotlinx.coroutines.CancellationException> { index.step(scope, { ++checks < 6 }, batchSize = 2) }
        assertEquals(listOf(1, 1, 1), (1..3).map { adultValue("$it") })
        val first = index.step(scope, { true }, batchSize = 2)
        assertFalse(first.done); assertEquals(2, first.changed)
        assertEquals(2, (1..3).count { adultValue("$it") == 0 })
        val second = index.step(scope, { true }, batchSize = 2)
        assertTrue(second.done); assertEquals(1, second.changed)
        assertEquals(OnDemandAdultProgress(true), index.step(scope, { true }, batchSize = 2))
    }

    @Test fun authoritativeAdultRecoveryStillExcludesHiddenLockedAndOtherProviders() = runBlocking {
        settings = settings.copy(parentalPin = "1234")
        user = user.copy(vodHiddenCategories = setOf("movie:provider:hidden"), lockedGroups = setOf("vod:movie:provider:locked"))
        val categories = listOf("adult" to "Adult", "hidden" to "Adult hidden", "locked" to "Adult locked")
        save(listOf(movie("1", "XXX", "adult", "42"), movie("2", "XXX", "hidden", "42"), movie("3", "XXX", "locked", "42")), categories = categories)
        save(listOf(movie("4", "XXX", "adult", "42", provider = "other")), "other", categories)
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        assertEquals(setOf("movie:provider:hidden", "movie:provider:locked", "movie:other:adult"), scope.excluded)
        OnDemandGenreSql(OnDemandStore.genreIndexDb()).replace(scope, 1, sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "42", 1)), { true }, minRows = 1)
        assertEquals(1L, regularProofs("1")); for (id in listOf("2", "3", "4")) assertEquals(0L, regularProofs(id))
    }

    @Test fun cachedCuratedRowsAreReprojectedAfterTheAdultIndexChangesWithoutNewRequests() = runBlocking {
        save(listOf(movie("1", "XXX", "adult", "42")), categories = listOf("adult" to "Adult"))
        val calls = AtomicInteger()
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ ->
            calls.incrementAndGet(); "{\"results\":[{\"id\":42,\"title\":\"XXX\"}]}"
        }, readCache = { null }, writeCache = {})
        val hidden = setOf(OnDemandTidyParts.of(OnDemandTidyList.TRENDING), OnDemandTidyParts.of(OnDemandTidyList.TOP_RATED), OnDemandTidyParts.DIRECTORS)
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        assertTrue(source.pages(scope, hidden).toList().last().rows.values.flatten().isEmpty())
        val before = calls.get()
        OnDemandGenreSql(OnDemandStore.genreIndexDb()).replace(scope, 1, sequenceOf(OnDemandGenreRow(VodKind.MOVIE, "42", 1)), { true }, minRows = 1)
        refreshAdult(scope)
        assertEquals(listOf("1"), source.pages(scope, hidden).toList().last().rows.values.flatten().map { it.item.id })
        assertEquals(before, calls.get())
    }

    @Test fun hiddenGenreSectionRepairsActualStoredMarksWithoutStartingTheBulkGenreWorker() = runBlocking {
        save(listOf(movie("1", "Sex Education", genre = "Drama")))
        OnDemandStore.genreIndexDb().execSQL("UPDATE items SET ad=1")
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        mockkObject(com.nuvio.app.features.profiles.ProfileRepository, OnDemandGenreIndexPlatform, com.nuvio.app.features.livetv.data.VideoPlaying)
        try {
            every { com.nuvio.app.features.profiles.ProfileRepository.activeProfileId } returns 1
            every { OnDemandGenreIndexPlatform.available } returns true
            every { com.nuvio.app.features.livetv.data.VideoPlaying.open } returns MutableStateFlow(0)
            io.mockk.coEvery { OnDemandGenreIndexPlatform.ensure(any(), any()) } answers { error("Genre worker must stay disabled") }
            OnDemandGenreIndex.ensure(scope, { true }, includeGenres = false)
            assertEquals(0, adultValue("1"))
            io.mockk.coVerify(exactly = 0) { OnDemandGenreIndexPlatform.ensure(any(), any()) }
        } finally { unmockkObject(com.nuvio.app.features.livetv.data.VideoPlaying, OnDemandGenreIndexPlatform, com.nuvio.app.features.profiles.ProfileRepository) }
    }

    private fun legacyDatabase(block: (SQLiteDatabase) -> Unit) {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("livetv_on_demand.db"), null).use { db ->
            db.execSQL("CREATE TABLE items(pl TEXT NOT NULL,kind TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,norm TEXT NOT NULL,icon TEXT,cat TEXT NOT NULL,ext TEXT,tmdb TEXT,year INTEGER,rating TEXT,added INTEGER NOT NULL DEFAULT 0,genre TEXT,h INTEGER,url TEXT,stalker TEXT,stalker_variant TEXT,plot TEXT,duration INTEGER,fl INTEGER,PRIMARY KEY(pl,kind,id))")
            db.execSQL("CREATE INDEX items_cat ON items(kind,pl,cat)")
            db.execSQL("CREATE INDEX items_tmdb ON items(kind,tmdb)")
            db.execSQL("CREATE INDEX items_norm ON items(kind,norm)")
            db.execSQL("CREATE INDEX items_added ON items(kind,added)")
            db.execSQL("CREATE TABLE categories(pl TEXT NOT NULL,kind TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(pl,kind,id))")
            block(db)
            db.version = 3
        }
    }

    @Test fun orderedIntersectionUsesProviderIndexesAndExcludesHiddenAdultAndUnavailableCopies() {
        save(listOf(movie("1"), movie("copy", "Film 1", tmdb = "1"), movie("2", "Named", tmdb = null),
            movie("3", category = "hidden"), movie("4", "Adult XXX"), movie("5", category = "adult"),
            movie("6", "Named", tmdb = null, year = 1990)), categories = listOf("films" to "Films", "hidden" to "Hidden", "adult" to "Adult"))
        save(listOf(movie("7", provider = "other")), "other")
        val picks = listOf(OnDemandTidyPick("8", "Unavailable", 2020), OnDemandTidyPick("2", "Named", 2020),
            OnDemandTidyPick("1", "Film 1", 2020), OnDemandTidyPick("1", "Film 1", 2020),
            OnDemandTidyPick("3", "Film 3"), OnDemandTidyPick("4", "Adult XXX"), OnDemandTidyPick("5", "Film 5"), OnDemandTidyPick("7", "Film 7"))
        val found = OnDemandStore.tidyInOrder(VodKind.MOVIE, picks, setOf("provider"), setOf("movie:provider:hidden"), 60)
        assertEquals(listOf(1, 2), found.map { it.first })
        assertEquals(listOf("2", "1"), found.map { it.second.id })
        assertEquals(2, found.last().second.copies)
    }

    @Test fun genreIndexPagesDistinctOwnedTitlesAndTracksProviderRemovalAndMetadataBits() {
        save((1..125).map { movie("$it", genre = "Action, Comedy") } + movie("200", category = "adult", genre = "Action"),
            categories = listOf("films" to "Films", "adult" to "Adult"))
        val bit = OnDemandTidyGenres.byKey("action")!!.bit
        val first = OnDemandStore.tidyGenreItems(VodKind.MOVIE, bit, setOf("provider"), emptySet(), 0, 60)
        val second = OnDemandStore.tidyGenreItems(VodKind.MOVIE, bit, setOf("provider"), emptySet(), 60, 60)
        val third = OnDemandStore.tidyGenreItems(VodKind.MOVIE, bit, setOf("provider"), emptySet(), 120, 60)
        assertEquals(125, (first + second + third).map { it.uid }.distinct().size)
        assertFalse((first + second + third).any { it.categoryId == "adult" })
        val documentary = OnDemandTidyGenres.byKey("documentary")!!
        OnDemandStore.cacheTidyGenres(VodKind.MOVIE, "1", documentary.mask)
        assertEquals(listOf("1"), OnDemandStore.tidyGenreItems(VodKind.MOVIE, documentary.bit, setOf("provider"), emptySet(), 0, 60).map { it.id })
        OnDemandStore.removeExcept(emptySet())
        assertTrue(OnDemandStore.tidyGenreKeys(VodKind.MOVIE, setOf("provider"), emptySet()).isEmpty())
    }

    @Test fun versionThreeUpgradeKeepsMediaIdentityAndSeedsGenreFoldersFromProviderCategories() {
        legacyDatabase { db ->
            db.execSQL("INSERT INTO categories VALUES('provider','movie','films','Comedy',0)")
            db.execSQL("INSERT INTO items(pl,kind,id,name,norm,cat,tmdb,year,added,url,plot,duration) VALUES('provider','movie','1','Film 1','film1','films','1',2020,1,'https://example.invalid/unchanged','Original plot',600)")
        }
        val original = requireNotNull(OnDemandStore.item("provider", VodKind.MOVIE, "1"))
        assertEquals("https://example.invalid/unchanged", original.url)
        assertEquals("Original plot", original.plot)
        assertEquals(600L, original.durationSecs)
        val comedy = OnDemandTidyGenres.byKey("comedy")!!.bit
        assertEquals(listOf(original), OnDemandStore.tidyGenreItems(VodKind.MOVIE, comedy, setOf("provider"), emptySet(), 0, 60))
    }

    @Test fun migratedGenreCursorCountsRejectedRawRowsWithoutDroppingLaterEligiblePages() = runBlocking {
        legacyDatabase { db ->
            db.execSQL("INSERT INTO categories VALUES('provider','movie','films','Action',0)")
            (1..125).forEach { id ->
                db.execSQL("INSERT INTO items(pl,kind,id,name,norm,cat,tmdb,year,added) VALUES('provider','movie',?,? ,?,'films',?,2020,?)",
                    arrayOf<Any>("$id", "Film $id", "film$id", "$id", id))
            }
            // v3 had no adult-name flag: the migration knows only the category is Action.
            db.execSQL("INSERT INTO items(pl,kind,id,name,norm,cat,tmdb,year,added) VALUES('provider','movie','adult','XXX Adult','xxxadult','films','999',2020,1000)")
        }
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ -> error("genre paging is local") },
            readCache = { null }, writeCache = { error("genre paging does not write metadata") })
        val first = source.genreItems(scope, "action", 0)
        assertEquals(59, first.items.size)
        assertEquals(60, first.nextOffset)
        assertFalse(first.exhausted)
        val second = source.genreItems(scope, "action", first.nextOffset)
        val third = source.genreItems(scope, "action", second.nextOffset)
        assertFalse(second.exhausted)
        assertTrue(third.exhausted)
        val ids = (first.items + second.items + third.items).map { it.item.id }
        assertEquals(125, ids.size)
        assertEquals(125, ids.distinct().size)
        assertFalse("adult" in ids)
    }

    @Test fun actualRepositoryRejectsStaleProfileProviderVisibilityAndParentalSnapshots() = runBlocking {
        save(listOf(movie("1"), movie("2", category = "adult")), categories = listOf("films" to "Films", "adult" to "Adult"))
        val picks = listOf(OnDemandTidyPick("1", "Film 1"), OnDemandTidyPick("2", "Film 2"))
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        assertEquals(listOf("1"), OnDemandRepository.tidyCatalog.inOrder(scope, picks, 60).map { it.item.id })
        profile.value = 2
        assertTrue(OnDemandRepository.tidyCatalog.inOrder(scope, picks, 60).isEmpty())
        profile.value = 1
        providers = providers.map { it.copy(enabled = false) }
        assertFalse(OnDemandRepository.tidyCatalog.isCurrent(scope))
        providers = providers.map { it.copy(enabled = true) }
        user = user.copy(vodHiddenCategories = setOf("movie:provider:films"))
        assertTrue(OnDemandRepository.tidyCatalog.inOrder(OnDemandRepository.tidyScope(VodKind.MOVIE, null), picks, 60).isEmpty())
        user = user.copy(vodHiddenCategories = emptySet(), lockedGroups = setOf("vod:movie:provider:films"))
        settings = settings.copy(parentalPin = "1234")
        assertTrue(OnDemandRepository.tidyCatalog.inOrder(OnDemandRepository.tidyScope(VodKind.MOVIE, null), picks, 60).isEmpty())
    }

    @Test fun foregroundMetadataIsBoundedProviderOnlyAndSavedWithoutProviderSecrets() = runBlocking {
        save((1..3).map { movie("$it", genre = "Action") })
        val active = AtomicInteger(); val maximum = AtomicInteger(); val calls = AtomicInteger()
        var cached: String? = null
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, params ->
            calls.incrementAndGet()
            val n = active.incrementAndGet(); maximum.updateAndGet { maxOf(it, n) }
            try {
                delay(10)
                val page = params["page"]!!.toInt()
                "{\"results\":[" + (1..20).joinToString(",") { offset ->
                    val id = (page - 1) * 20 + offset
                    "{\"id\":$id,\"title\":\"Film $id\",\"adult\":${id == 3},\"genre_ids\":[28]}"
                } + "]}"
            } finally { active.decrementAndGet() }
        }, readCache = { cached }, writeCache = { cached = it }, now = { 2_000_000_000L })
        val hidden = setOf(OnDemandTidyParts.DIRECTORS, OnDemandTidyParts.GENRES)
        val states = source.pages(OnDemandRepository.tidyScope(VodKind.MOVIE, null), hidden).toList()
        assertEquals(15, calls.get())
        assertTrue(maximum.get() in 1..3)
        assertEquals(0, active.get())
        assertTrue(states.last().rows.values.all { row -> row.map { it.item.id } == listOf("1", "2") })
        assertFalse(states.last().loading)
        assertFalse(requireNotNull(cached).contains("private-secret"))
        assertFalse(requireNotNull(cached).contains("Private provider"))
        assertFalse(requireNotNull(cached).contains("\"playlistId\""))
        // A fresh instance starts with disk data and keeps it when the network is unavailable.
        val offline = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ -> error("offline") },
            readCache = { cached }, writeCache = { error("must keep the saved copy") }, now = { 2_000_000_000L + 5 * 3_600_000L })
        val offlineStates = offline.pages(OnDemandRepository.tidyScope(VodKind.MOVIE, null), hidden).toList()
        assertEquals(listOf("1", "2"), offlineStates.first().rows[OnDemandTidyList.TRENDING].orEmpty().map { it.item.id })
        assertTrue(offlineStates.last().saved)
    }

    @Test fun cancelledOrChangedProfileRequestsCannotPublishLateRows() = runBlocking {
        save(listOf(movie("1")))
        val started = CompletableDeferred<Unit>(); val stopped = CompletableDeferred<Unit>()
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }, readCache = { null }, writeCache = { error("cancelled work must not persist") })
        val observed = mutableListOf<OnDemandTidyPage>()
        val task = async { source.pages(OnDemandRepository.tidyScope(VodKind.MOVIE, null), emptySet()).toList(observed) }
        withTimeout(3_000) { started.await() }
        task.cancelAndJoin()
        withTimeout(3_000) { stopped.await() }
        assertTrue(observed.all { it.rows.values.all { row -> row.isEmpty() } })
        val changed = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ ->
            profile.value = 2
            "{\"results\":[{\"id\":1,\"title\":\"Film 1\"}]}"
        }, readCache = { null }, writeCache = { error("stale scope must not persist") })
        val old = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        assertTrue(changed.pages(old, emptySet()).toList().all { it.rows.values.all { row -> row.isEmpty() } })
    }

    @Test fun sameSourceRetriesInterruptedColdListButBacksOffCompletedHttpFailures() = runBlocking {
        save(listOf(movie("1")))
        val mode = AtomicInteger(0); val calls = AtomicInteger(); val started = CompletableDeferred<Unit>()
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ ->
            calls.incrementAndGet()
            if (mode.get() == 0) { started.complete(Unit); awaitCancellation() }
            else "{\"results\":[{\"id\":1,\"title\":\"Film 1\"}]}"
        }, readCache = { null }, writeCache = {})
        val hidden = setOf(OnDemandTidyParts.of(OnDemandTidyList.POPULAR), OnDemandTidyParts.of(OnDemandTidyList.TOP_RATED),
            OnDemandTidyParts.DIRECTORS, OnDemandTidyParts.GENRES)
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val task = async { source.pages(scope, hidden).toList() }
        withTimeout(3_000) { started.await() }
        task.cancelAndJoin()
        val interrupted = calls.get()
        mode.set(1)
        assertEquals(listOf("1"), source.pages(scope, hidden).toList().last().rows[OnDemandTidyList.TRENDING].orEmpty().map { it.item.id })
        assertEquals(interrupted + 5, calls.get())

        val failedCalls = AtomicInteger()
        val time = java.util.concurrent.atomic.AtomicLong(2_000_000_000L)
        val failed = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ ->
            failedCalls.incrementAndGet(); error("HTTP unavailable")
        }, readCache = { null }, writeCache = {}, now = time::get)
        failed.pages(scope, hidden).toList()
        assertEquals(5, failedCalls.get())
        failed.pages(scope, hidden).toList()
        assertEquals(5, failedCalls.get())
        time.addAndGet(3_600_001L)
        failed.pages(scope, hidden).toList()
        assertEquals(10, failedCalls.get())
    }

    @Test fun sameSourceRetriesAnInterruptedDirectorBatchOnReturn() = runBlocking {
        save(listOf(movie("1"), movie("2")))
        val mode = AtomicInteger(0); val credits = AtomicInteger(); val started = CompletableDeferred<Unit>()
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { path, _ ->
            if (path.endsWith("/credits")) {
                credits.incrementAndGet()
                if (mode.get() == 0) { started.complete(Unit); awaitCancellation() }
                else "{\"crew\":[{\"id\":50,\"name\":\"A Director\",\"job\":\"Director\"}]}"
            } else "{\"crew\":[{\"id\":1,\"title\":\"Film 1\",\"job\":\"Director\"},{\"id\":2,\"title\":\"Film 2\",\"job\":\"Director\"}]}"
        }, readCache = { null }, writeCache = {})
        val hidden = OnDemandTidyList.entries.mapTo(HashSet()) { OnDemandTidyParts.of(it) } + OnDemandTidyParts.GENRES
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val task = async { source.pages(scope, hidden).toList() }
        withTimeout(3_000) { started.await() }
        task.cancelAndJoin()
        val interrupted = credits.get()
        mode.set(1)
        val result = source.pages(scope, hidden).toList().last()
        assertEquals(interrupted + 2, credits.get())
        assertEquals(listOf("1", "2"), result.directors.single().items.map { it.item.id })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun actualScreenLifecycleCancelsRequestsAtStopAndResumesTheSameSource() = runBlocking {
        save(listOf(movie("1")))
        user = user.copy(vodTidyHidden = setOf(OnDemandTidyParts.of(OnDemandTidyList.POPULAR), OnDemandTidyParts.of(OnDemandTidyList.TOP_RATED),
            OnDemandTidyParts.DIRECTORS, OnDemandTidyParts.GENRES))
        val mode = AtomicInteger(0); val calls = AtomicInteger(); val active = AtomicInteger()
        val started = CompletableDeferred<Unit>(); val resumed = CompletableDeferred<Unit>()
        val coldWave = 3 // Actual OnDemandTidySource semaphore admission, with two pages still queued.
        val retireColdWave = CompletableDeferred<Unit>()
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ ->
            val cold = mode.get() == 0
            val requestNumber = calls.incrementAndGet(); active.incrementAndGet()
            try {
                if (cold) {
                    if (requestNumber == coldWave) started.complete(Unit)
                    awaitCancellation()
                } else "{\"results\":[{\"id\":1,\"title\":\"Film 1\"}]}"
            } finally {
                // Hold all admitted permits until STOP has cancelled the queued pages too.
                if (cold) withContext(NonCancellable) { retireColdWave.await() }
                active.decrementAndGet()
            }
        }, readCache = { null }, writeCache = {})
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.CREATED }
        }
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val task = async {
                collectOnDemandTidyWhileStarted(owner.lifecycle, source, scope,
                    onPage = { if (!it.loading && it.rows.values.any { row -> row.isNotEmpty() }) resumed.complete(Unit) },
                    onFailure = { error("unexpected lifecycle collection failure") })
            }
            try {
                delay(25)
                assertEquals(0, calls.get())
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                withTimeout(3_000) { started.await() }
                assertEquals(coldWave, calls.get())
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                retireColdWave.complete(Unit)
                withTimeout(3_000) { while (active.get() != 0) delay(5) }
                val stoppedCalls = calls.get()
                delay(25)
                assertEquals(stoppedCalls, calls.get())
                assertEquals(0, active.get())
                mode.set(1)
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                withTimeout(3_000) { resumed.await() }
                assertEquals(stoppedCalls + 5, calls.get())
            } finally {
                retireColdWave.complete(Unit)
                owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                task.cancelAndJoin()
            }
        } finally { Dispatchers.resetMain() }
    }

    @Test fun directorFoldersContainOwnedFilmsOnlyAndHonourTvHiddenFolderKeys() = runBlocking {
        save(listOf(movie("1"), movie("2")))
        var cached: String? = null
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { path, _ ->
            when {
                path.endsWith("/credits") -> "{\"crew\":[{\"id\":50,\"name\":\"A Director\",\"job\":\"Director\"}]}"
                path == "person/50/movie_credits" -> "{\"crew\":[{\"id\":1,\"title\":\"Film 1\",\"job\":\"Director\"},{\"id\":2,\"title\":\"Film 2\",\"job\":\"Director\"},{\"id\":999,\"title\":\"Not owned\",\"job\":\"Director\"}]}"
                else -> error("lists are disabled")
            }
        }, readCache = { cached }, writeCache = { cached = it })
        val hidden = OnDemandTidyList.entries.mapTo(HashSet()) { OnDemandTidyParts.of(it) } + OnDemandTidyParts.GENRES
        val scope = OnDemandRepository.tidyScope(VodKind.MOVIE, null)
        val page = source.pages(scope, hidden).toList().last()
        assertEquals(listOf("1", "2"), page.directors.single().items.map { it.item.id })
        assertTrue(source.pages(scope, hidden + "dir50").toList().last().directors.isEmpty())
    }

    @Test fun genreAliasesAndMalformedCacheFallBackWithoutExtraNetworkWork() = runBlocking {
        assertEquals(OnDemandTidyGenres.byKey("action")!!.mask or OnDemandTidyGenres.byKey("comedy")!!.mask,
            OnDemandTidyGenres.fromText("Acción, Comédie"))
        val combined = OnDemandTidyGenres.byKey("scifi")!!.mask or OnDemandTidyGenres.byKey("fantasy")!!.mask
        assertEquals(combined, OnDemandTidyGenres.fromTmdb(listOf(10765)))
        save(listOf(movie("1", genre = "Action")))
        val hidden = OnDemandTidyList.entries.mapTo(HashSet()) { OnDemandTidyParts.of(it) } + OnDemandTidyParts.DIRECTORS
        val source = OnDemandTidySource(OnDemandRepository.tidyCatalog, request = { _, _ -> error("all network parts disabled") },
            readCache = { "{unreadable" }, writeCache = { error("nothing to replace") })
        val states = source.pages(OnDemandRepository.tidyScope(VodKind.MOVIE, null), hidden + "action").toList()
        assertTrue(states.last().genres.isEmpty())
        assertFalse(states.last().loading)
    }
}
