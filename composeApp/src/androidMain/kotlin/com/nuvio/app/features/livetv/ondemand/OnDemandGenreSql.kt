package com.nuvio.app.features.livetv.ondemand

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException

/** Small streaming batches join the existing items_tmdb index. Catalog rows stay in SQL. */
internal class OnDemandGenreSql(private val db: SQLiteDatabase) {
    fun applied(scope: OnDemandTidyScope, made: Long): Boolean {
        val key = OnDemandGenreFeed.scopeKey(scope)
        return scope.providers.isNotEmpty() && scope.providers.all { source ->
            db.rawQuery("SELECT 1 FROM tidy_feed_applied WHERE scope=? AND pl=? AND kind=? AND made=?",
                arrayOf(key, source.id, scope.kind.key, made.toString())).use { it.moveToFirst() }
        }
    }

    fun replace(scope: OnDemandTidyScope, made: Long, rows: Sequence<OnDemandGenreRow>, current: () -> Boolean,
        minRows: Int = OnDemandGenreFeed.MIN_ROWS): Int {
        require(made > 0 && scope.providers.isNotEmpty())
        val providers = scope.providers.map { it.id }.toSet()
        // Exact regular TMDB evidence may rescue a misleading adult label. Explicit
        // source/hidden/locked exclusions remain identical to the caller's policy.
        val allowed = "i.kind='${scope.kind.key}' AND i.pl IN (${providers.joinToString(",") { quote(it) }})" +
            if (scope.excluded.isEmpty()) "" else " AND (i.kind||':'||i.pl||':'||i.cat) NOT IN (${scope.excluded.joinToString(",") { quote(it) }})"
        val bits = OnDemandTidyGenres.all.joinToString(" UNION ALL ") { "SELECT ${it.bit} AS bit, ${it.mask} AS mask" }
        fun checkCurrent() { if (!current()) throw CancellationException("Genre catalog changed") }
        db.beginTransactionNonExclusive()
        try {
            checkCurrent()
            db.execSQL("CREATE TEMP TABLE genre_feed_batch(kind TEXT NOT NULL,tmdb TEXT NOT NULL,bits INTEGER NOT NULL)")
            db.execSQL("CREATE TEMP TABLE genre_feed_output(pl TEXT NOT NULL,kind TEXT NOT NULL,id TEXT NOT NULL,bit INTEGER NOT NULL,PRIMARY KEY(pl,kind,id,bit))")
            var count = 0
            var recognized = 0
            var pending = 0
            fun flush() {
                if (pending == 0) return
                checkCurrent()
                db.execSQL("INSERT OR IGNORE INTO genre_feed_output SELECT i.pl,i.kind,i.id,b.bit FROM genre_feed_batch g JOIN items i INDEXED BY items_tmdb ON i.kind=g.kind AND i.tmdb=g.tmdb JOIN ($bits) b ON (g.bits & b.mask)!=0 WHERE $allowed")
                // The exact regular identity remains useful even when its genres are not
                // supported here. Count the non-rendered proof inside the same tag bound.
                db.execSQL("INSERT OR IGNORE INTO genre_feed_output SELECT i.pl,i.kind,i.id,${OnDemandAdultSql.REGULAR_PROOF_BIT} FROM genre_feed_batch g JOIN items i INDEXED BY items_tmdb ON i.kind=g.kind AND i.tmdb=g.tmdb WHERE $allowed")
                val tagged = db.compileStatement("SELECT COUNT(*) FROM genre_feed_output").use { it.simpleQueryForLong() }
                check(tagged <= OnDemandGenreFeed.MAX_TAGS) { "Genre result limit exceeded" }
                db.delete("genre_feed_batch", null, null)
                pending = 0
            }
            db.compileStatement("INSERT INTO genre_feed_batch(kind,tmdb,bits) VALUES(?,?,?)").use { statement ->
                for (row in rows) {
                    check(++count <= OnDemandGenreFeed.MAX_ROWS) { "Genre row limit exceeded" }
                    if (count % 128 == 0) checkCurrent()
                    if (row.kind != scope.kind) continue
                    if (row.bits != 0) recognized++
                    statement.clearBindings(); statement.bindString(1, row.kind.key); statement.bindString(2, row.tmdb)
                    statement.bindLong(3, row.bits.toLong()); statement.executeInsert()
                    if (++pending >= 1024) flush()
                }
            }
            flush()
            check(count >= minRows) { "Incomplete genre feed" }
            check(recognized > 0) { "Genre feed contains no recognized genres" }
            checkCurrent()
            // Replace only this visible scope's feed-owned bits. Provider/curated provenance
            // remains independent; another profile's hidden categories are not rewritten.
            db.execSQL("DELETE FROM tidy_genres WHERE origin=1 AND EXISTS(SELECT 1 FROM items i WHERE i.pl=tidy_genres.pl AND i.kind=tidy_genres.kind AND i.id=tidy_genres.id AND $allowed)")
            db.execSQL("DELETE FROM tidy_genres WHERE origin=0 AND EXISTS(SELECT 1 FROM genre_feed_output o JOIN items i ON i.pl=o.pl AND i.kind=o.kind AND i.id=o.id WHERE o.pl=tidy_genres.pl AND o.kind=tidy_genres.kind AND o.id=tidy_genres.id AND o.bit>=0 AND trim(IFNULL(i.genre,''))='')")
            db.execSQL("INSERT OR IGNORE INTO tidy_genres(pl,kind,id,bit,origin) SELECT pl,kind,id,bit,1 FROM genre_feed_output")
            db.execSQL("UPDATE items SET ad=0 WHERE rowid IN(SELECT i.rowid FROM genre_feed_output o JOIN items i ON i.pl=o.pl AND i.kind=o.kind AND i.id=o.id)")
            db.execSQL("DELETE FROM tidy_genres WHERE bit=-1 AND EXISTS(SELECT 1 FROM items i WHERE i.pl=tidy_genres.pl AND i.kind=tidy_genres.kind AND i.id=tidy_genres.id AND $allowed) AND EXISTS(SELECT 1 FROM tidy_genres g WHERE g.pl=tidy_genres.pl AND g.kind=tidy_genres.kind AND g.id=tidy_genres.id AND g.bit>=0)")
            db.execSQL("INSERT OR IGNORE INTO tidy_genres(pl,kind,id,bit,origin) SELECT i.pl,i.kind,i.id,-1,0 FROM items i WHERE $allowed AND NOT EXISTS(SELECT 1 FROM tidy_genres g WHERE g.pl=i.pl AND g.kind=i.kind AND g.id=i.id AND g.bit>=-1)")
            OnDemandAdultSql.invalidate(db)
            val key = OnDemandGenreFeed.scopeKey(scope)
            db.compileStatement("INSERT OR REPLACE INTO tidy_feed_applied(scope,pl,kind,made) VALUES(?,?,?,?)").use { statement ->
                for (source in providers) {
                    statement.clearBindings(); statement.bindString(1, key); statement.bindString(2, source)
                    statement.bindString(3, scope.kind.key); statement.bindLong(4, made); statement.executeInsert()
                }
            }
            db.execSQL("DELETE FROM tidy_feed_applied WHERE rowid NOT IN(SELECT rowid FROM tidy_feed_applied ORDER BY rowid DESC LIMIT 128)")
            val result = db.compileStatement("SELECT COUNT(*) FROM(SELECT pl,kind,id FROM genre_feed_output GROUP BY pl,kind,id)").use { it.simpleQueryForLong().toInt() }
            db.execSQL("DROP TABLE genre_feed_batch"); db.execSQL("DROP TABLE genre_feed_output")
            checkCurrent()
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    companion object {
        fun upgrade(db: SQLiteDatabase) {
            // Older than v4 creates the current table first; v4 already has the old table.
            val hasOrigin = db.rawQuery("PRAGMA table_info(tidy_genres)", null).use { rows ->
                var found = false
                while (rows.moveToNext()) if (rows.getString(rows.getColumnIndexOrThrow("name")) == "origin") found = true
                found
            }
            if (!hasOrigin) db.execSQL("ALTER TABLE tidy_genres ADD COLUMN origin INTEGER NOT NULL DEFAULT 0")
            schema(db)
        }
        fun schema(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS tidy_feed_applied(scope TEXT NOT NULL,pl TEXT NOT NULL,kind TEXT NOT NULL,made INTEGER NOT NULL,PRIMARY KEY(scope,pl,kind))")
        }
        private fun quote(value: String) = "'" + value.replace("'", "''") + "'"
    }
}
