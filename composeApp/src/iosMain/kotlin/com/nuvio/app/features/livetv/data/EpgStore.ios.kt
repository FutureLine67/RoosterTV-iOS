package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.EpgAssignment
import com.nuvio.app.features.livetv.model.EpgProgram
import platform.Foundation.NSRecursiveLock

private const val EPG_DB_VERSION = 4
private const val MAX_SHOW_MS = 8L * 60 * 60 * 1000
private const val EPG_SCAN_PAGE = 500
private const val READ_TRIES = 3

internal actual object EpgStore {
    private val database by lazy { IosSqliteDatabase("livetv_guide.db") }
    private val schemaLock = NSRecursiveLock()
    private var schemaReady = false

    actual fun replaceAll(
        fingerprint: String,
        programs: Map<String, List<EpgProgram>>,
        auto: Map<String, EpgAssignment>,
    ) = replaceGuide(fingerprint, auto) { db ->
        val budget = GuideMemoryBudget()
        insertChannels(db, programs.keys) { channel ->
            if (VideoPlaying.movieOpen.value) throw GuidePlaybackStarted()
            budget.check()
            programs.getValue(channel)
        }
    }

    internal fun replaceStaged(
        fingerprint: String,
        schedules: Map<String, GuideSchedule>,
        auto: Map<String, EpgAssignment>,
    ) = replaceGuide(fingerprint, auto) { db ->
        insertChannels(db, schedules.keys) { channel ->
            if (VideoPlaying.movieOpen.value) throw GuidePlaybackStarted()
            schedules.getValue(channel).read()
        }
    }

    private fun replaceGuide(
        fingerprint: String,
        auto: Map<String, EpgAssignment>,
        insert: (IosSqliteSession) -> Unit,
    ) = database.access { db ->
        ensureSchema(db)
        db.transaction {
            db.exec("DROP INDEX IF EXISTS programs_ch_start")
            db.exec("DROP INDEX IF EXISTS programs_stop")
            db.exec("DROP INDEX IF EXISTS programs_start")
            db.execute("DELETE FROM programs")
            db.execute("DELETE FROM auto")
            insert(db)
            putAuto(db, auto)
            createIndices(db)
            putFingerprint(db, fingerprint)
        }
    }

    actual fun replaceChannels(
        fingerprint: String,
        channels: Set<String>,
        programs: Map<String, List<EpgProgram>>,
        auto: Map<String, EpgAssignment>,
    ) = database.access { db ->
        ensureSchema(db)
        db.transaction {
            channels.forEach { channel ->
                db.execute("DELETE FROM programs WHERE ch = ?", listOf(channel))
                db.execute("DELETE FROM auto WHERE ch = ?", listOf(channel))
            }
            insertAll(db, programs.filterKeys { it in channels })
            putAuto(db, auto.filterKeys { it in channels })
            putFingerprint(db, fingerprint)
        }
    }

    actual fun fingerprint(): String? = database.access { db ->
        ensureSchema(db)
        db.query("SELECT v FROM meta WHERE k = 'fingerprint'") { it.string(0) }.firstOrNull()
    }

    actual fun range(
        fromMs: Long,
        toMs: Long,
        light: Boolean,
        channels: Collection<String>?,
    ): Map<String, List<EpgProgram>> = readWithRetry(emptyMap()) {
        database.access { db ->
            ensureSchema(db)
            val output = HashMap<String, ArrayList<EpgProgram>>()
            val sourceIdentities = HashMap<String, String>()
            val columns = if (light) {
                "ch, start, stop, title, ep, icon, stalker_program, stalker_archive, stalker_source"
            } else {
                "ch, start, stop, title, descr, cat, ep, icon, year, people, stalker_program, stalker_archive, stalker_source"
            }
            val timeArgs = listOf(fromMs - MAX_SHOW_MS, toMs, fromMs)

            fun read(filter: String, channelArgs: List<Any?>) {
                db.forEachRow(
                    "SELECT $columns FROM programs WHERE $filter start >= ? AND start < ? AND stop > ?",
                    channelArgs + timeArgs,
                ) { row ->
                    val program = if (light) {
                        EpgProgram(
                            startMs = row.long(1),
                            stopMs = row.long(2),
                            title = row.string(3).orEmpty(),
                            episode = row.string(4),
                            icon = row.string(5),
                            stalkerProgramId = row.string(6),
                            stalkerArchiveAvailable = row.int(7) != 0,
                            stalkerSourceIdentity = row.string(8)?.let { sourceIdentities.getOrPut(it) { it } },
                        )
                    } else {
                        EpgProgram(
                            startMs = row.long(1),
                            stopMs = row.long(2),
                            title = row.string(3).orEmpty(),
                            description = row.string(4),
                            category = row.string(5),
                            episode = row.string(6),
                            icon = row.string(7),
                            year = if (row.isNull(8)) null else row.int(8),
                            people = row.string(9)?.split('\u001F').orEmpty(),
                            stalkerProgramId = row.string(10),
                            stalkerArchiveAvailable = row.int(11) != 0,
                            stalkerSourceIdentity = row.string(12)?.let { sourceIdentities.getOrPut(it) { it } },
                        )
                    }
                    output.getOrPut(row.string(0).orEmpty()) { ArrayList() }.add(program)
                }
            }

            if (channels == null) {
                read("", emptyList())
            } else {
                channels.distinct().chunked(400).forEach { part ->
                    read("ch IN (${part.joinToString(",") { "?" }}) AND", part)
                }
            }
            output.values.forEach { it.sortBy(EpgProgram::startMs) }
            output
        }
    }

    actual fun rangeForGuideCoverage(
        fromMs: Long,
        toMs: Long,
        channels: Collection<String>,
    ): Map<String, List<EpgProgram>>? = readWithRetry<Map<String, List<EpgProgram>>?>(null) {
        database.access { db ->
            ensureSchema(db)
            val output = HashMap<String, ArrayList<EpgProgram>>()
            val sourceIdentities = HashMap<String, String>()
            val columns = "ch, start, stop, title, descr, cat, ep, icon, year, people, stalker_program, stalker_archive, stalker_source"

            fun read(part: List<String>) {
                val rows = db.query(
                    "SELECT $columns FROM programs WHERE ch IN (${part.joinToString(",") { "?" }}) AND start < ? AND stop > ?",
                    part + listOf(toMs, fromMs),
                ) { row ->
                    row.string(0).orEmpty() to EpgProgram(
                        startMs = row.long(1),
                        stopMs = row.long(2),
                        title = row.string(3).orEmpty(),
                        description = row.string(4),
                        category = row.string(5),
                        episode = row.string(6),
                        icon = row.string(7),
                        year = if (row.isNull(8)) null else row.int(8),
                        people = row.string(9)?.split('\u001F').orEmpty(),
                        stalkerProgramId = row.string(10),
                        stalkerArchiveAvailable = row.int(11) != 0,
                        stalkerSourceIdentity = row.string(12)?.let { sourceIdentities.getOrPut(it) { it } },
                    )
                }
                rows.forEach { (channel, program) -> output.getOrPut(channel) { ArrayList() } += program
                }
            }

            channels.distinct().chunked(400).forEach(::read)
            output.values.forEach { it.sortBy(EpgProgram::startMs) }
            output
        }
    }

    actual fun channelRange(ch: String, fromMs: Long, toMs: Long): List<EpgProgram> =
        range(fromMs, toMs, light = false, channels = listOf(ch))[ch].orEmpty()

    actual fun program(ch: String, startMs: Long): EpgProgram? =
        range(startMs, startMs + 1, light = false, channels = listOf(ch))[ch]?.firstOrNull { it.startMs == startMs }

    actual fun findByWords(
        fromMs: Long,
        toMs: Long,
        minStopMs: Long,
        words: Collection<String>,
        inDescription: Boolean,
        limit: Int,
    ): List<Pair<String, EpgProgram>> = readWithRetry(emptyList()) {
        database.access { db ->
            ensureSchema(db)
            val clean = words.map(String::trim).filter { it.length >= 3 }.distinct()
            if (clean.isEmpty() || limit <= 0) return@access emptyList()
            val output = ArrayList<Pair<String, EpgProgram>>()
            val sourceIdentities = HashMap<String, String>()
            val seen = HashSet<String>()
            fun like(word: String) = "%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            clean.chunked(if (inDescription) 180 else 360).forEach { part ->
                if (output.size >= limit) return@forEach
                val conditions = part.flatMap {
                    if (inDescription) listOf("title LIKE ? ESCAPE '\\'", "descr LIKE ? ESCAPE '\\'")
                    else listOf("title LIKE ? ESCAPE '\\'")
                }.joinToString(" OR ")
                val args = listOf(fromMs, toMs, minStopMs) + part.flatMap { word ->
                    if (inDescription) listOf(like(word), like(word)) else listOf(like(word))
                }
                val rows = db.query(
                    "SELECT ch, start, stop, title, descr, cat, stalker_program, stalker_archive, stalker_source FROM programs " +
                        "WHERE start >= ? AND start < ? AND stop > ? AND ($conditions) LIMIT ${limit - output.size}",
                    args,
                ) { row ->
                    val channel = row.string(0).orEmpty()
                    val start = row.long(1)
                    if (!seen.add("$channel|$start")) return@query null
                    channel to EpgProgram(
                        startMs = start,
                        stopMs = row.long(2),
                        title = row.string(3).orEmpty(),
                        description = row.string(4),
                        category = row.string(5),
                        stalkerProgramId = row.string(6),
                        stalkerArchiveAvailable = row.int(7) != 0,
                        stalkerSourceIdentity = row.string(8)?.let { sourceIdentities.getOrPut(it) { it } },
                    )
                }.filterNotNull()
                output += rows
            }
            output
        }
    }

    actual fun scanListings(
        fromMs: Long,
        toMs: Long,
        minStopMs: Long,
        requireComplete: Boolean,
        onRow: (ch: String, start: Long, stop: Long, title: String, descr: String?, cat: String?) -> Unit,
    ) = database.access { db ->
        ensureSchema(db)
        var lastStart = fromMs - 1
        var lastRow = 0L
        while (true) {
            val rows = try {
                db.query(
                    "SELECT rowid, ch, start, stop, title, descr, cat FROM programs " +
                        "WHERE start >= ? AND start < ? AND stop > ? " +
                        "AND (start > ? OR (start = ? AND rowid > ?)) ORDER BY start, rowid LIMIT $EPG_SCAN_PAGE",
                    listOf(fromMs, toMs, minStopMs, lastStart, lastStart, lastRow),
                ) { row ->
                    ListingRow(
                        rowId = row.long(0),
                        channel = row.string(1).orEmpty(),
                        start = row.long(2),
                        stop = row.long(3),
                        title = row.string(4).orEmpty(),
                        description = row.string(5),
                        category = row.string(6),
                    )
                }
            } catch (error: IllegalStateException) {
                if (requireComplete) throw error
                return@access
            }
            rows.forEach { row ->
                lastStart = row.start
                lastRow = row.rowId
                onRow(row.channel, row.start, row.stop, row.title, row.description, row.category)
            }
            if (rows.size < EPG_SCAN_PAGE) return@access
        }
    }

    actual fun nowNext(channels: Collection<String>, nowMs: Long): Map<String, NowNext> {
        if (channels.isEmpty()) return emptyMap()
        val window = range(nowMs, nowMs + 6 * 60 * 60 * 1000L, light = true, channels = channels)
        return window.mapValues { (_, programs) ->
            val now = programs.firstOrNull { nowMs >= it.startMs && nowMs < it.stopMs }
            val next = programs.firstOrNull { it.startMs >= (now?.stopMs ?: nowMs) }
            NowNext(now, next)
        }
    }

    actual fun autoMatches(): Map<String, EpgAssignment> = readWithRetry(emptyMap()) {
        database.access { db ->
            ensureSchema(db)
            db.query("SELECT ch, source, xmltv FROM auto") { row ->
                row.string(0).orEmpty() to EpgAssignment(row.string(1).orEmpty(), row.string(2).orEmpty())
            }.toMap()
        }
    }

    actual fun deleteChannels(channels: Collection<String>) = database.access { db ->
        ensureSchema(db)
        if (channels.isEmpty()) return@access
        db.transaction {
            channels.forEach { channel ->
                db.execute("DELETE FROM programs WHERE ch = ?", listOf(channel))
                db.execute("DELETE FROM auto WHERE ch = ?", listOf(channel))
            }
        }
    }

    actual fun purgeOlderThan(beforeMs: Long): Int = database.access { db ->
        ensureSchema(db)
        db.execute("DELETE FROM programs WHERE stop < ?", listOf(beforeMs))
    }

    actual fun compact() = database.access { db ->
        ensureSchema(db)
        runCatching {
            val pageSize = db.query("PRAGMA page_size") { it.long(0) }.firstOrNull() ?: 4096L
            val freePages = db.query("PRAGMA freelist_count") { it.long(0) }.firstOrNull() ?: 0L
            val pageCount = db.query("PRAGMA page_count") { it.long(0) }.firstOrNull() ?: 0L
            if (freePages * pageSize >= 8L * 1024 * 1024 && pageCount > 0 && freePages * 4 >= pageCount) {
                db.exec("VACUUM")
            }
        }
        Unit
    }

    actual fun clear() = database.access { db ->
        ensureSchema(db)
        db.transaction {
            db.execute("DELETE FROM programs")
            db.execute("DELETE FROM auto")
            db.execute("DELETE FROM meta")
            Unit
        }
    }

    actual fun count(): Long = database.access { db ->
        ensureSchema(db)
        db.query("SELECT COUNT(*) FROM programs") { it.long(0) }.firstOrNull() ?: 0L
    }

    private fun insertAll(db: IosSqliteSession, programs: Map<String, List<EpgProgram>>) =
        insertChannels(db, programs.keys) { programs.getValue(it) }

    private fun insertChannels(db: IosSqliteSession, channels: Set<String>, load: (String) -> List<EpgProgram>) {
        val sql = "INSERT INTO programs (ch, start, stop, title, descr, cat, ep, icon, year, people, stalker_program, stalker_archive, stalker_source) " +
            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)"
        db.withStatement(sql) { stmt ->
            channels.forEach { channel ->
                load(channel).forEach { program ->
                    stmt.bindAll(
                        listOf(
                            channel,
                            program.startMs,
                            program.stopMs,
                            program.title,
                            program.description,
                            program.category,
                            program.episode,
                            program.icon,
                            program.year,
                            program.people.takeIf { it.isNotEmpty() }?.joinToString("\u001F"),
                            program.stalkerProgramId,
                            program.stalkerArchiveAvailable,
                            program.stalkerSourceIdentity,
                        ),
                    )
                    stmt.run()
                    stmt.reset()
                }
            }
        }
    }

    private fun putAuto(db: IosSqliteSession, auto: Map<String, EpgAssignment>) {
        db.withStatement("INSERT OR REPLACE INTO auto (ch, source, xmltv) VALUES (?,?,?)") { stmt ->
            auto.forEach { (channel, assignment) ->
                stmt.bindAll(listOf(channel, assignment.sourceId, assignment.xmltvId))
                stmt.run()
                stmt.reset()
            }
        }
    }

    private fun putFingerprint(db: IosSqliteSession, value: String) {
        db.execute("INSERT OR REPLACE INTO meta (k, v) VALUES ('fingerprint', ?)", listOf(value))
    }

    private fun createIndices(db: IosSqliteSession) {
        db.exec("CREATE INDEX IF NOT EXISTS programs_ch_start ON programs(ch, start)")
        db.exec("CREATE INDEX IF NOT EXISTS programs_stop ON programs(stop)")
        db.exec("CREATE INDEX IF NOT EXISTS programs_start ON programs(start)")
    }

    private fun ensureSchema(db: IosSqliteSession) {
        schemaLock.lock()
        try {
            if (schemaReady) return
            db.exec(
                "CREATE TABLE IF NOT EXISTS programs (" +
                    "ch TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, title TEXT NOT NULL, " +
                    "descr TEXT, cat TEXT, ep TEXT, icon TEXT, year INTEGER, people TEXT, stalker_program TEXT, " +
                    "stalker_archive INTEGER NOT NULL DEFAULT 0, stalker_source TEXT)",
            )
            db.exec("CREATE TABLE IF NOT EXISTS auto (ch TEXT PRIMARY KEY, source TEXT NOT NULL, xmltv TEXT NOT NULL)")
            db.exec("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT)")
            val columns = db.query("PRAGMA table_info(programs)") { it.string(1).orEmpty() }.toSet()
            if ("stalker_program" !in columns) db.exec("ALTER TABLE programs ADD COLUMN stalker_program TEXT")
            if ("stalker_archive" !in columns) db.exec("ALTER TABLE programs ADD COLUMN stalker_archive INTEGER NOT NULL DEFAULT 0")
            if ("stalker_source" !in columns) db.exec("ALTER TABLE programs ADD COLUMN stalker_source TEXT")
            createIndices(db)
            db.exec("PRAGMA user_version=$EPG_DB_VERSION")
            schemaReady = true
        } finally {
            schemaLock.unlock()
        }
    }

    private fun <T> readWithRetry(empty: T, block: () -> T): T {
        repeat(READ_TRIES - 1) {
            try {
                return block()
            } catch (_: IllegalStateException) {
            }
        }
        return runCatching(block).getOrDefault(empty)
    }
}

private data class ListingRow(
    val rowId: Long,
    val channel: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val description: String?,
    val category: String?,
)
