package com.nuvio.app.features.livetv

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.nuvio.app.features.livetv.ondemand.OnDemandStore
import com.nuvio.app.features.livetv.ondemand.VodCategory
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.VodSort
import com.nuvio.app.features.livetv.home.homeVodCategoryItems
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import kotlinx.coroutines.runBlocking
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/** Exercise the real production catalog SQL, including saved TV seeds and page boundaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnDemandShuffleTest {
    @get:Rule val temporary = TemporaryFolder()
    private var previous: SQLiteOpenHelper? = null
    private var previousHideForeign = false
    private val helperField get() = OnDemandStore.javaClass.getDeclaredField("helper").apply { isAccessible = true }

    @Before fun setup() {
        val databases = temporary.newFolder("databases")
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): File = File(databases, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                openOrCreateDatabase(name, mode, factory, null)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        }
        previous = helperField.get(OnDemandStore) as? SQLiteOpenHelper
        previousHideForeign = OnDemandStore.javaClass.getDeclaredField("hideForeign").apply { isAccessible = true }.getBoolean(OnDemandStore)
        val constructor = OnDemandStore.javaClass.declaredClasses.single { it.simpleName == "Helper" }
            .getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
        helperField.set(OnDemandStore, constructor.newInstance(context))
        OnDemandStore.setHideForeign(false)
        OnDemandStore.replace("provider", VodKind.MOVIE, listOf("films" to "Films", "hidden" to "Hidden"),
            (1..200).asSequence().map { id -> VodItem("provider", VodKind.MOVIE, "$id", "Film $id", null,
                if (id <= 180) "films" else "hidden", "mp4", null, 2020, null, id.toLong()) })
    }

    @After fun cleanup() {
        (helperField.get(OnDemandStore) as? SQLiteOpenHelper)?.close()
        helperField.set(OnDemandStore, previous)
        OnDemandStore.setHideForeign(previousHideForeign)
    }

    @Test fun savedShuffleIsStableAcrossPagesAndDoesNotDropOrRepeatTitles() {
        val category = VodCategory("provider", VodKind.MOVIE, "films", "Films", 180)
        fun page(offset: Int, seed: Long) = OnDemandStore.items(VodKind.MOVIE, category, emptySet(), 60, offset, VodSort.SHUFFLE, true, seed).map { it.uid }
        val first = page(0, 1234L)
        val second = page(60, 1234L)
        val third = page(120, 1234L)
        assertEquals(first, page(0, 1234L))
        assertEquals(180, (first + second + third).distinct().size)
        assertNotEquals(first, page(0, 1_500_000_000L))
    }

    @Test fun shuffleStillExcludesHiddenProviderGroups() {
        val rows = OnDemandStore.items(VodKind.MOVIE, null, setOf("movie:provider:hidden"), 200, 0, VodSort.SHUFFLE, true, 1234L)
        assertEquals(180, rows.size)
        assertFalse(rows.any { it.categoryId == "hidden" })
    }

    @Test fun homeRowUsesTheSavedGroupSeedAndObservesAChangedSelection() = runBlocking {
        val category = VodCategory("provider", VodKind.MOVIE, "films", "Films", 180)
        val settings = LiveTvSettings(vodDefaultSort = "SHUFFLE:1")
        val user = LiveUserState(vodSorts = mapOf(category.uid to "SHUFFLE:1234"))
        val home = homeVodCategoryItems(category, emptySet(), user, settings).map { it.uid }
        val shelf = OnDemandStore.items(VodKind.MOVIE, category, emptySet(), 40, 0, VodSort.SHUFFLE, true, 1234L).map { it.uid }
        assertEquals(shelf, home)
        val changed = homeVodCategoryItems(category, emptySet(), user.copy(vodSorts = mapOf(category.uid to "SHUFFLE:1500000000")), settings).map { it.uid }
        assertNotEquals(home, changed)
        assertEquals(emptyList(), homeVodCategoryItems(category, setOf(category.uid), user, settings))
    }

    @Test fun homeRowUsesDefaultShuffleSeedWhenGroupSortIsAbsentOrInvalid() = runBlocking {
        val category = VodCategory("provider", VodKind.MOVIE, "films", "Films", 180)
        val settings = LiveTvSettings(vodDefaultSort = "SHUFFLE:1500000000")
        val shelf = OnDemandStore.items(VodKind.MOVIE, category, emptySet(), 40, 0, VodSort.SHUFFLE, true, 1_500_000_000L).map { it.uid }
        for (user in listOf(LiveUserState(), LiveUserState(vodSorts = mapOf(category.uid to "UNSUPPORTED:7")))) {
            assertEquals(shelf, homeVodCategoryItems(category, emptySet(), user, settings).map { it.uid })
        }
    }
}
