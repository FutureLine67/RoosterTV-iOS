package com.nuvio.app.features.livetv

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.ondemand.*
import kotlinx.coroutines.CancellationException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnDemandGenreSqlTest {
    private fun database(): SQLiteDatabase = SQLiteDatabase.create(null).apply {
        execSQL("CREATE TABLE items(pl TEXT,kind TEXT,id TEXT,tmdb TEXT,cat TEXT,ad INTEGER,genre TEXT)")
        execSQL("CREATE INDEX items_tmdb ON items(kind,tmdb)")
        execSQL("CREATE TABLE tidy_genres(pl TEXT,kind TEXT,id TEXT,bit INTEGER,origin INTEGER DEFAULT 0,PRIMARY KEY(pl,kind,id,bit))")
        OnDemandGenreSql.schema(this)
    }
    private fun scope() = OnDemandTidyScope(1, 1, VodKind.MOVIE, null,
        listOf(PlaylistSource("own", "Own", "https://example.invalid/list")), setOf("movie:own:hidden"),
        listOf(VodCategory("own", VodKind.MOVIE, "group", "Films", 1)), LiveTvSettings(), LiveUserState(vodTidy = true), emptySet())
    private fun tags(db: SQLiteDatabase, id: String): Set<Int> = db.rawQuery("SELECT bit FROM tidy_genres WHERE id=? AND bit>=-1", arrayOf(id)).use { c ->
        buildSet { while(c.moveToNext()) add(c.getInt(0)) }
    }

    @Test fun indexedJoinTouchesOnlyCurrentProviderIdsAndPreservesCuratedAndProviderGenres() {
        database().use { db ->
            for ((pl,id,cat,adult) in listOf(listOf("own","one","group","0"),listOf("other","other","group","0"),
                listOf("own","hidden","hidden","0"),listOf("own","adult","group","1"))) {
                db.execSQL("INSERT INTO items VALUES(?, 'movie', ?, '42', ?, ?, NULL)", arrayOf<Any>(pl,id,cat,adult.toInt()))
                db.execSQL("INSERT INTO tidy_genres VALUES(?,'movie',?,-1,0)", arrayOf(pl,id))
            }
            db.execSQL("INSERT INTO items VALUES('own','movie','provider','42','group',0,'Drama')")
            db.execSQL("INSERT INTO tidy_genres VALUES('own','movie','provider',5,0)")
            db.execSQL("INSERT INTO tidy_genres VALUES('own','movie','one',3,2)")
            db.execSQL("INSERT INTO tidy_genres VALUES('own','movie','one',0,1)")
            db.execSQL("INSERT INTO items VALUES('own','movie','wrong','99','group',0,NULL)")
            db.execSQL("INSERT INTO tidy_genres VALUES('own','movie','wrong',-1,0)")
            val sql = OnDemandGenreSql(db)
            // A prior adult hint is recoverable when this exact TMDB ID is a regular title.
            assertEquals(3, sql.replace(scope(), 1, sequenceOf(OnDemandGenreRow(VodKind.MOVIE,"42",1 shl 2)), { true }, minRows=1))
            assertEquals(setOf(2,3), tags(db,"one")); assertEquals(setOf(2,5), tags(db,"provider"))
            assertEquals(setOf(-1), tags(db,"other")); assertEquals(setOf(-1), tags(db,"hidden")); assertEquals(setOf(2), tags(db,"adult"))
            assertEquals(setOf(-1), tags(db,"wrong"))
            assertTrue(sql.applied(scope(), 1)); assertFalse(sql.applied(scope(), 2))
        }
    }

    @Test fun cancelledOrIncompleteStreamingReplacementRollsBackAllGenreAndReceiptChanges() {
        database().use { db ->
            db.execSQL("INSERT INTO items VALUES('own','movie','one','42','group',0,NULL)")
            db.execSQL("INSERT INTO tidy_genres VALUES('own','movie','one',0,1)")
            val sql = OnDemandGenreSql(db)
            assertFailsWith<IllegalStateException> { sql.replace(scope(),2,sequenceOf(OnDemandGenreRow(VodKind.MOVIE,"42",4)),{true}) }
            assertEquals(setOf(0),tags(db,"one")); assertFalse(sql.applied(scope(),2))
            var current=true
            val rows=sequence { yield(OnDemandGenreRow(VodKind.MOVIE,"42",4));current=false }
            assertFailsWith<CancellationException> { sql.replace(scope(),2,rows,{current},minRows=1) }
            assertEquals(setOf(0),tags(db,"one"));assertFalse(sql.applied(scope(),2))
        }
    }

    @Test fun v4AndAlreadyUpdatedV3TableUpgradesPreserveExistingGenresExactly() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE tidy_genres(pl TEXT,kind TEXT,id TEXT,bit INTEGER,PRIMARY KEY(pl,kind,id,bit))")
            db.execSQL("INSERT INTO tidy_genres VALUES('own','movie','one',3)")
            OnDemandGenreSql.upgrade(db)
            OnDemandGenreSql.upgrade(db)
            db.rawQuery("SELECT pl,kind,id,bit,origin FROM tidy_genres",null).use { c ->
                assertTrue(c.moveToFirst());assertEquals("own",c.getString(0));assertEquals("movie",c.getString(1))
                assertEquals("one",c.getString(2));assertEquals(3,c.getInt(3));assertEquals(0,c.getInt(4));assertFalse(c.moveToNext())
            }
        }
    }
}
