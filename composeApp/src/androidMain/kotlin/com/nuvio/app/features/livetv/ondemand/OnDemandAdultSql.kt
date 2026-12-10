package com.nuvio.app.features.livetv.ondemand

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import com.nuvio.app.features.livetv.parental.ParentalControls
import kotlinx.coroutines.CancellationException

/** Derived marks only: bounded SQL pages, no catalogue materialization or remote lookup. */
internal class OnDemandAdultSql(private val db: SQLiteDatabase) {
    private data class Row(val row: Long, val adult: Boolean, val old: Int)

    fun isAdult(item: VodItem): Boolean = db.rawQuery(
        "SELECT i.name,i.genre,i.cat,i.tmdb,c.name,${regular()} FROM items i LEFT JOIN categories c ON c.pl=i.pl AND c.kind=i.kind AND c.id=i.cat WHERE i.pl=? AND i.kind=? AND i.id=?",
        arrayOf(item.playlistId, item.kind.key, item.id),
    ).use { c ->
        if (!c.moveToFirst() || c.isNull(4) || c.getString(0) != item.name ||
            c.getString(1) != item.genre || c.getString(2) != item.categoryId || c.getString(3) != item.tmdbId) true
        else c.getInt(5) != 1 && (ParentalControls.isAdultTitle(c.getString(0), c.getString(1)) || ParentalControls.isAdult(c.getString(4)))
    }

    fun step(scope: OnDemandTidyScope, current: () -> Boolean, batchSize: Int = 512, cancellation: CancellationSignal? = null): OnDemandAdultProgress {
        require(batchSize in 1..512)
        fun checkCurrent() { if (!current()) throw CancellationException("Adult index owner changed") }
        checkCurrent()
        if (scope.providers.isEmpty()) return OnDemandAdultProgress(true)
        val receipt = RECEIPT_PREFIX + OnDemandGenreFeed.scopeKey(scope)
        db.beginTransactionNonExclusive()
        try {
            checkCurrent()
            val cursor = db.rawQuery("SELECT made FROM tidy_feed_applied WHERE scope=? AND pl='' AND kind=?", arrayOf(receipt, scope.kind.key), cancellation).use {
                if (it.moveToFirst()) it.getLong(0) else 0L
            }
            if (cursor == -1L) return OnDemandAdultProgress(true)
            val providers = scope.providers.map { it.id }.distinct().joinToString(",", transform = ::quote)
            val excluded = if (scope.excluded.isEmpty()) "" else " AND (i.kind||':'||i.pl||':'||i.cat) NOT IN (${scope.excluded.joinToString(",", transform = ::quote)})"
            val rows = ArrayList<Row>(batchSize)
            db.rawQuery("SELECT i.rowid,i.name,i.genre,c.name,${regular()},i.ad FROM items i LEFT JOIN categories c ON c.pl=i.pl AND c.kind=i.kind AND c.id=i.cat WHERE i.kind=? AND i.pl IN ($providers)$excluded AND i.rowid>? ORDER BY i.rowid LIMIT $batchSize",
                arrayOf(scope.kind.key, cursor.toString()), cancellation).use { c ->
                while (c.moveToNext()) {
                    checkCurrent()
                    val adult = c.isNull(3) || (c.getInt(4) != 1 &&
                        (ParentalControls.isAdultTitle(c.getString(1), c.getString(2)) || ParentalControls.isAdult(c.getString(3))))
                    rows += Row(c.getLong(0), adult, c.getInt(5))
                }
            }
            var changed = 0
            db.compileStatement("UPDATE items SET ad=? WHERE rowid=?").use { statement ->
                for (row in rows) {
                    checkCurrent()
                    val value = if (row.adult) 1 else 0
                    if (row.old == value) continue
                    statement.clearBindings(); statement.bindLong(1, value.toLong()); statement.bindLong(2, row.row)
                    changed += statement.executeUpdateDelete()
                }
            }
            val done = rows.size < batchSize
            db.execSQL("INSERT OR REPLACE INTO tidy_feed_applied(scope,pl,kind,made) VALUES(?,'',?,?)",
                arrayOf<Any>(receipt, scope.kind.key, if (done) -1L else rows.last().row))
            checkCurrent()
            db.setTransactionSuccessful()
            return OnDemandAdultProgress(done, changed)
        } finally { db.endTransaction() }
    }

    companion object {
        /** A feed-proven regular TMDB identity, never a visible genre or Other folder. */
        const val REGULAR_PROOF_BIT = -2
        private const val RECEIPT_PREFIX = "adult-v${ParentalControls.ADULT_RULE_VERSION}:"
        fun regular(alias: String = "i"): String = "($alias.tmdb IS NOT NULL AND $alias.tmdb!='' AND EXISTS(SELECT 1 FROM tidy_genres rg WHERE rg.pl=$alias.pl AND rg.kind=$alias.kind AND rg.id=$alias.id AND ((rg.origin IN (1,2) AND rg.bit>=0) OR (rg.origin=1 AND rg.bit=$REGULAR_PROOF_BIT))))"
        /** Called inside the import/genre writer's transaction, including source replacement. */
        fun invalidate(db: SQLiteDatabase) { db.execSQL("DELETE FROM tidy_feed_applied WHERE scope LIKE ?", arrayOf("$RECEIPT_PREFIX%")) }
        private fun quote(value: String) = "'" + value.replace("'", "''") + "'"
    }
}
