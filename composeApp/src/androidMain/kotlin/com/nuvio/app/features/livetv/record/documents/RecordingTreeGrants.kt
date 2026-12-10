package com.nuvio.app.features.livetv.record.documents

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import kotlinx.coroutines.*
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

internal enum class RecordingTreeReference { UNUSED, USED, UNKNOWN }

internal interface RecordingTreeGrantAccess {
    fun persisted(tree: Uri): Map<Uri, Int>
    fun take(tree: Uri, flags: Int)
    fun release(tree: Uri, flags: Int)
    fun references(tree: Uri): RecordingTreeReference
}

/** One original flag snapshot for ALL overlapping acquisitions of the exact tree. */
internal class RecordingTreeGrantGroups(private val access: RecordingTreeGrantAccess,
    private val cleanup: ((() -> Unit) -> Unit)) {
    internal class Group(val tree: Uri) {
        val baselineReady = java.util.concurrent.CountDownLatch(1)
        val retired = java.util.concurrent.CountDownLatch(1)
        @Volatile var baseline: Map<Uri, Int>? = null
        @Volatile var baselineFailure: Exception? = null
        var owners = 0
        var io = 1 // the first original-permission read also owns the group
        var retiring = false
    }
    private val lock = Any()
    private val groups = mutableMapOf<Pair<String, String>, Group>()

    /** Called on IO. Only its short ownership bookkeeping uses lock. */
    fun begin(tree: Uri): Token {
        val key = key(tree)
        while (true) {
            var created = false
            val group = synchronized(lock) {
                (groups[key] ?: Group(tree).also { groups[key] = it; created = true }).also {
                    if (!it.retiring) it.owners++
                }
            }
            if (group.retiring) { group.retired.await(); continue }
            if (created) {
                try { group.baseline = access.persisted(tree).toMap() }
                catch (error: Exception) { group.baselineFailure = error }
                finally { group.baselineReady.countDown(); finishIo(key, group) }
            }
            return Token(key, group)
        }
    }
    private fun finishIo(key: Pair<String, String>, group: Group) {
        synchronized(lock) { group.io--; check(group.io >= 0) }
        retireIfIdle(key, group)
    }
    private fun retireIfIdle(key: Pair<String, String>, group: Group) {
        val retire = synchronized(lock) {
            if (groups[key] !== group || group.owners != 0 || group.io != 0 || group.retiring) false
            else { group.retiring = true; true }
        }
        if (!retire) return
        // A new IO begin waits for this exact retirement; UI close never waits or does Binder IO.
        cleanup {
            try {
                val references = runCatching { access.references(group.tree) }.getOrDefault(RecordingTreeReference.UNKNOWN)
                val baseline = group.baseline
                if (references == RecordingTreeReference.UNUSED && baseline != null && group.baselineFailure == null) {
                    // Provider canonicalization cannot turn an original permission into a new bit.
                    val original = baseline.values.fold(0) { flags, value -> flags or value }
                    runCatching { access.persisted(group.tree) }.getOrDefault(emptyMap()).forEach { (uri, flags) ->
                        val newlyAcquired = flags and original.inv() and FLAGS
                        if (newlyAcquired != 0) runCatching { access.release(uri, newlyAcquired) }
                    }
                }
            } finally {
                synchronized(lock) { if (groups[key] === group) groups.remove(key) }
                group.retired.countDown()
            }
        }
    }
    inner class Token internal constructor(private val key: Pair<String, String>, private val group: Group) : Closeable {
        private val closed = AtomicBoolean(false)
        fun acquire(current: () -> Boolean) {
            synchronized(lock) {
                check(!closed.get() && groups[key] === group && !group.retiring && group.owners > 0)
                group.io++
            }
            try {
                group.baselineReady.await() // IO only; another token's close remains prompt
                group.baselineFailure?.let { throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED, it) }
                fun checkCurrent() {
                    if (closed.get() || !current()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                }
                checkCurrent()
                access.take(group.tree, FLAGS)
                val granted = access.persisted(group.tree).values.fold(0) { flags, value -> flags or value }
                if (granted and FLAGS != FLAGS) throw RecordingDocumentException(RecordingDocumentDenial.RECONNECT)
                checkCurrent()
            } finally { finishIo(key, group) }
        }
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            synchronized(lock) { check(group.owners > 0); group.owners-- }
            retireIfIdle(key, group)
        }
    }
    companion object {
        const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        fun key(uri: Uri): Pair<String, String> {
            require(uri.scheme == "content" && uri.query == null && uri.fragment == null && DocumentsContract.isTreeUri(uri))
            return requireNotNull(uri.authority) to DocumentsContract.getTreeDocumentId(uri)
        }
        fun same(a: Uri, b: Uri): Boolean = runCatching { key(a) == key(b) }.getOrDefault(false)
    }
}

/** Shared only by recording registration and the existing finite-download picker. */
internal object RecordingTreeGrants {
    private val lock = Any()
    private var groups: RecordingTreeGrantGroups? = null
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun begin(context: Context, tree: Uri): RecordingTreeGrantGroups.Token = synchronized(lock) {
        val app = context.applicationContext
        val access = groups ?: RecordingTreeGrantGroups(AndroidAccess(app)) { work -> cleanupScope.launch { work() } }
            .also { groups = it }
        access.begin(tree)
    }
    fun temporary(context: Context, tree: Uri, writable: Boolean): Boolean = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (writable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        context.checkUriPermission(tree, Process.myPid(), Process.myUid(), flags) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private class AndroidAccess(private val context: Context) : RecordingTreeGrantAccess {
        private val resolver get() = context.contentResolver
        override fun persisted(tree: Uri): Map<Uri, Int> = resolver.persistedUriPermissions
            .filter { RecordingTreeGrantGroups.same(it.uri, tree) }.associate { permission ->
                permission.uri to ((if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0))
            }
        override fun take(tree: Uri, flags: Int) { resolver.takePersistableUriPermission(tree, flags) }
        override fun release(tree: Uri, flags: Int) { resolver.releasePersistableUriPermission(tree, flags) }
        override fun references(tree: Uri): RecordingTreeReference {
            // A corrupt/unknown private registry means ownership cannot be excluded: preserve grants.
            when (val raw = AndroidRecordingDocumentStore(context.filesDir).read()) {
                RecordingDocumentStoredState.Unreadable -> return RecordingTreeReference.UNKNOWN
                RecordingDocumentStoredState.Absent -> Unit
                is RecordingDocumentStoredState.Present -> {
                    val state = RecordingDocumentStateCodec.decode(raw.text) ?: return RecordingTreeReference.UNKNOWN
                    if (state.roots.any { RecordingTreeGrantGroups.same(Uri.parse(it.treeUri), tree) }) return RecordingTreeReference.USED
                }
            }
            val saved = context.getSharedPreferences("playlist_download_folders", Context.MODE_PRIVATE).all
            for ((name, value) in saved) {
                if (!name.startsWith("uri_")) continue
                val uri = value as? String ?: return RecordingTreeReference.UNKNOWN
                if (uri.isBlank()) continue
                val parsed = Uri.parse(uri)
                if (runCatching { RecordingTreeGrantGroups.key(parsed) }.isFailure) return RecordingTreeReference.UNKNOWN
                if (RecordingTreeGrantGroups.same(parsed, tree)) return RecordingTreeReference.USED
            }
            return RecordingTreeReference.UNUSED
        }
    }
}
