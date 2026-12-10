package com.nuvio.app.features.livetv.record.documents

import kotlinx.coroutines.CompletableDeferred
import java.util.UUID

/** Two already-prepared external reads at most. Service identity is distinct from session ID. */
internal class RecordingDocumentServiceSessions {
    internal class Entry(val session: RecordingDocumentReadSession) {
        val id = session.sessionId
        val incarnation: String = UUID.randomUUID().toString()
        val ready = CompletableDeferred<Boolean>()
        var service: Any? = null
    }
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private fun valid(session: RecordingDocumentReadSession) = session.sessionId.length in 16..96 &&
        session.sessionId.all { it.isLetterOrDigit() && it.code < 128 || it in "_-" } &&
        runCatching(session::isCurrent).getOrDefault(false)
    fun admit(session: RecordingDocumentReadSession): Entry? {
        val entry = synchronized(lock) {
            val existing = entries[session.sessionId]
            when {
                existing?.session === session && valid(session) -> existing
                existing != null || entries.size >= 2 || !valid(session) -> null
                else -> Entry(session).also { entries[session.sessionId] = it }
            }
        }
        if (entry == null) runCatching(session::close)
        return entry
    }
    fun current(entry: Entry): Boolean = synchronized(lock) {
        entries[entry.id] === entry && entry.session.sessionId == entry.id && valid(entry.session)
    }
    fun claim(id: String, incarnation: String, service: Any): Entry? = synchronized(lock) {
        entries[id]?.takeIf { it.incarnation == incarnation && it.session.sessionId == it.id && valid(it.session) && (it.service == null || it.service === service) }
            ?.also { it.service = service }
    }
    fun removeCommand(id: String, incarnation: String) {
        val expected = synchronized(lock) { entries[id]?.takeIf { it.incarnation == incarnation } }
        if (expected != null) remove(id, expected)
    }
    fun removeSession(session: RecordingDocumentReadSession) {
        val expected = synchronized(lock) { entries.values.firstOrNull { it.session === session } }
        if (expected != null) remove(expected.id, expected) else runCatching(session::close)
    }
    fun acknowledge(entry: Entry, service: Any): Boolean = synchronized(lock) {
        if (entries[entry.id] !== entry || entry.session.sessionId != entry.id || entry.service !== service || !valid(entry.session)) false
        else { entry.ready.complete(true); true }
    }
    fun snapshot(service: Any): List<Entry> = synchronized(lock) {
        entries.values.filter { it.service === service && it.session.sessionId == it.id && valid(it.session) }
    }
    fun count(): Int = synchronized(lock) { entries.size }
    fun remove(id: String, expected: Entry? = null) {
        val removed = synchronized(lock) {
            entries[id]?.takeIf { expected == null || it === expected }?.also { entries.remove(id) }
        }
        retire(removed)
    }
    fun retireStale() {
        val stale = synchronized(lock) {
            entries.values.filter { it.session.sessionId != it.id || !valid(it.session) }.also { list -> list.forEach { entries.remove(it.id) } }
        }
        stale.forEach(::retire)
    }
    fun destroy(service: Any) {
        val owned = synchronized(lock) {
            entries.values.filter { it.service === service }.also { list -> list.forEach { entries.remove(it.id) } }
        }
        owned.forEach(::retire)
    }
    private fun retire(entry: Entry?) {
        if (entry == null) return
        // Never close sockets or enter a caller's cleanup while holding the registry lock.
        try { runCatching(entry.session::close) } finally { entry.ready.complete(false) }
    }
}
