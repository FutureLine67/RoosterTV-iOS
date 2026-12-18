package com.nuvio.app.features.livetv.data

import cnames.structs.sqlite3
import cnames.structs.sqlite3_stmt
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.value
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.sqlite3.SQLITE_DONE
import platform.sqlite3.SQLITE_MISUSE
import platform.sqlite3.SQLITE_NULL
import platform.sqlite3.SQLITE_OK
import platform.sqlite3.SQLITE_OPEN_CREATE
import platform.sqlite3.SQLITE_OPEN_FULLMUTEX
import platform.sqlite3.SQLITE_OPEN_READWRITE
import platform.sqlite3.SQLITE_ROW
import platform.sqlite3.sqlite3_bind_double
import platform.sqlite3.sqlite3_bind_int64
import platform.sqlite3.sqlite3_bind_null
import platform.sqlite3.sqlite3_bind_text
import platform.sqlite3.sqlite3_changes
import platform.sqlite3.sqlite3_column_count
import platform.sqlite3.sqlite3_column_double
import platform.sqlite3.sqlite3_column_int
import platform.sqlite3.sqlite3_column_int64
import platform.sqlite3.sqlite3_column_name
import platform.sqlite3.sqlite3_column_text
import platform.sqlite3.sqlite3_column_type
import platform.sqlite3.sqlite3_errmsg
import platform.sqlite3.sqlite3_exec
import platform.sqlite3.sqlite3_finalize
import platform.sqlite3.sqlite3_last_insert_rowid
import platform.sqlite3.sqlite3_open_v2
import platform.sqlite3.sqlite3_prepare_v2
import platform.sqlite3.sqlite3_reset
import platform.sqlite3.sqlite3_step
import platform.sqlite3.sqlite3_clear_bindings

@OptIn(ExperimentalForeignApi::class)
private val SQLITE_TRANSIENT: CPointer<CFunction<(COpaquePointer?) -> Unit>>? = (-1L).toCPointer()

@OptIn(ExperimentalForeignApi::class)
internal object IosLiveTvPaths {
    private val fileManager = NSFileManager.defaultManager
    private val base by lazy { "${NSHomeDirectory()}/Library/Application Support/Nuvio/LiveTV" }

    fun directory(name: String): String {
        requireComponent(name)
        ensureDirectory(base)
        val path = "$base/$name"
        ensureDirectory(path)
        return path
    }

    fun file(directory: String, name: String): String {
        requireComponent(directory)
        requireComponent(name)
        return "${this.directory(directory)}/$name".also(::protectFile)
    }

    fun database(name: String): String {
        requireComponent(name)
        ensureDirectory(base)
        return "$base/$name".also(::protectFile)
    }

    fun ensureDirectory(path: String) {
        if (!fileManager.fileExistsAtPath(path)) {
            check(fileManager.createDirectoryAtPath(path, true, null, null)) { "Couldn't create Live TV storage" }
        }
        check(fileManager.setAttributes(
            mapOf("NSFileProtectionKey" to "NSFileProtectionCompleteUntilFirstUserAuthentication"),
            ofItemAtPath = path,
            error = null,
        )) { "Couldn't protect Live TV storage" }
        check(NSURL.fileURLWithPath(path).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)) {
            "Couldn't exclude Live TV storage from device backups"
        }
    }

    fun protectFile(path: String) {
        if (!fileManager.fileExistsAtPath(path)) return
        check(fileManager.setAttributes(
            mapOf("NSFileProtectionKey" to "NSFileProtectionCompleteUntilFirstUserAuthentication"),
            ofItemAtPath = path,
            error = null,
        )) { "Couldn't protect Live TV file storage" }
    }

    private fun requireComponent(value: String) {
        require(value.isNotBlank() && value != "." && value != ".." && '/' !in value && '\\' !in value)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class IosSqliteDatabase(fileName: String) {
    private val initializationLock = NSRecursiveLock()
    private val path = IosLiveTvPaths.database(fileName)
    private var initialized = false

    fun <T> access(block: (IosSqliteSession) -> T): T {
        val db = open()
        return try {
            block(IosSqliteSession(db))
        } finally {
            sqlite3_closeQuietly(db)
        }
    }

    private fun open(): CPointer<sqlite3> {
        initialize()
        val db = openRaw()
        return try {
            IosSqliteSession(db).apply {
                exec("PRAGMA synchronous=NORMAL")
                exec("PRAGMA busy_timeout=5000")
            }
            db
        } catch (error: Throwable) {
            sqlite3_closeQuietly(db)
            throw error
        }
    }

    private fun initialize() {
        initializationLock.lock()
        try {
            if (initialized) return
            val db = openRaw()
            try {
                IosSqliteSession(db).exec("PRAGMA journal_mode=WAL")
                IosSqliteSession(db).exec("PRAGMA synchronous=NORMAL")
                IosSqliteSession(db).exec("PRAGMA busy_timeout=5000")
                initialized = true
            } finally {
                sqlite3_closeQuietly(db)
            }
        } finally {
            initializationLock.unlock()
        }
    }

    private fun openRaw(): CPointer<sqlite3> = memScoped {
            val output = alloc<CPointerVar<sqlite3>>()
            val flags = SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_FULLMUTEX
            val result = sqlite3_open_v2(path, output.ptr, flags, null)
            val db = output.value
            if (result != SQLITE_OK || db == null) {
                val detail = db?.let { sqlite3_errmsg(it)?.toKString() }.orEmpty()
                db?.let(::sqlite3_closeQuietly)
                error("Couldn't open Live TV storage${detail.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}")
            }
            try {
                IosLiveTvPaths.protectFile(path)
                db
            } catch (error: Throwable) {
                sqlite3_closeQuietly(db)
                throw error
            }
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun sqlite3_closeQuietly(db: CPointer<sqlite3>) {
    platform.sqlite3.sqlite3_close(db)
}

@OptIn(ExperimentalForeignApi::class)
internal class IosSqliteSession(private val db: CPointer<sqlite3>) {
    fun exec(sql: String) {
        val result = memScoped { sqlite3_exec(db, sql, null, null, null) }
        check(result == SQLITE_OK) { errorMessage() }
    }

    fun execute(sql: String, args: List<Any?> = emptyList()): Int = withStatement(sql) { stmt ->
        stmt.bindAll(args)
        stmt.run()
        sqlite3_changes(db)
    }

    fun lastInsertRowId(): Long = platform.sqlite3.sqlite3_last_insert_rowid(db)

    fun <T> query(sql: String, args: List<Any?> = emptyList(), row: (IosSqliteRow) -> T): List<T> {
        val rows = ArrayList<T>()
        forEachRow(sql, args) { rows.add(row(it)) }
        return rows
    }

    fun forEachRow(sql: String, args: List<Any?>, consume: (IosSqliteRow) -> Unit) {
        withStatement(sql) { stmt ->
            stmt.bindAll(args)
            while (true) {
                when (val result = sqlite3_step(stmt.pointer)) {
                    SQLITE_ROW -> consume(IosSqliteRow(stmt.pointer))
                    SQLITE_DONE -> break
                    else -> error("SQLite query failed ($result): ${errorMessage()}")
                }
            }
        }
    }

    fun <T> transaction(block: () -> T): T {
        exec("BEGIN IMMEDIATE")
        return try {
            val result = block()
            exec("COMMIT")
            result
        } catch (error: Throwable) {
            runCatching { exec("ROLLBACK") }
            throw error
        }
    }

    fun changes(): Int = sqlite3_changes(db)

    private fun errorMessage(): String = sqlite3_errmsg(db)?.toKString() ?: "SQLite error"

    fun <T> withStatement(sql: String, block: (IosSqliteStatement) -> T): T = memScoped {
        val output = alloc<CPointerVar<sqlite3_stmt>>()
        val result = sqlite3_prepare_v2(db, sql, -1, output.ptr, null)
        check(result == SQLITE_OK) { "SQLite prepare failed ($result): ${errorMessage()}" }
        val pointer = output.value ?: error("SQLite returned no statement")
        val stmt = IosSqliteStatement(pointer)
        try {
            block(stmt)
        } finally {
            stmt.clearBindings()
            sqlite3_finalize(pointer)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class IosSqliteStatement(
    internal val pointer: CPointer<sqlite3_stmt>,
) {
    fun bindAll(values: List<Any?>) {
        values.forEachIndexed { index, value -> bind(index + 1, value) }
    }

    fun bind(index: Int, value: Any?) {
        val result = when (value) {
            null -> sqlite3_bind_null(pointer, index)
            is String -> {
                val bytes = value.encodeToByteArray()
                sqlite3_bind_text(pointer, index, value, bytes.size, SQLITE_TRANSIENT)
            }
            is Byte -> sqlite3_bind_int64(pointer, index, value.toLong())
            is Short -> sqlite3_bind_int64(pointer, index, value.toLong())
            is Int -> sqlite3_bind_int64(pointer, index, value.toLong())
            is Long -> sqlite3_bind_int64(pointer, index, value)
            is Float -> sqlite3_bind_double(pointer, index, value.toDouble())
            is Double -> sqlite3_bind_double(pointer, index, value)
            is Boolean -> sqlite3_bind_int64(pointer, index, if (value) 1L else 0L)
            else -> error("Unsupported SQLite value: ${value::class.simpleName}")
        }
        check(result == SQLITE_OK) { "SQLite bind failed ($result)" }
    }

    fun run() {
        val result = sqlite3_step(pointer)
        check(result == SQLITE_DONE || result == SQLITE_ROW) { "SQLite write failed ($result)" }
    }

    fun reset() {
        sqlite3_reset(pointer)
        clearBindings()
    }

    fun clearBindings() {
        val result = sqlite3_clear_bindings(pointer)
        if (result != SQLITE_OK && result != SQLITE_MISUSE) error("SQLite clear bindings failed ($result)")
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class IosSqliteRow(private val statement: CPointer<sqlite3_stmt>) {
    val columnCount: Int get() = sqlite3_column_count(statement)

    fun index(name: String): Int {
        for (column in 0 until columnCount) {
            if (sqlite3_column_name(statement, column)?.toKString() == name) return column
        }
        return -1
    }

    fun isNull(index: Int): Boolean = sqlite3_column_type(statement, index) == SQLITE_NULL
    fun string(index: Int): String? =
        if (isNull(index)) null else sqlite3_column_text(statement, index)?.reinterpret<ByteVar>()?.toKString()
    fun string(name: String): String? = string(index(name))
    fun long(index: Int): Long = sqlite3_column_int64(statement, index)
    fun long(name: String): Long = long(index(name))
    fun int(index: Int): Int = sqlite3_column_int(statement, index)
    fun int(name: String): Int = int(index(name))
    fun double(index: Int): Double = sqlite3_column_double(statement, index)
    fun double(name: String): Double = double(index(name))
}
