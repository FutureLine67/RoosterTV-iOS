package com.nuvio.app.features.livetv.record.documents

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.atomic

internal sealed interface RecordingDocumentStoredState {
    data object Absent : RecordingDocumentStoredState
    data class Present(val text: String) : RecordingDocumentStoredState
    data object Unreadable : RecordingDocumentStoredState
}

internal interface RecordingDocumentStateStore {
    fun read(): RecordingDocumentStoredState
    /** Exact previous private bytes and current operation must still match at publication. */
    fun compareAndWrite(expected: String?, next: String, current: () -> Boolean): Boolean
}

/** Small private state only. Full media IO/hashes never run under this monitor. */
internal class RecordingDocumentRegistry(private val store: RecordingDocumentStateStore) {
    private val lock = SynchronizedObject()
    private var loaded = false
    private var raw: String? = null
    private var snapshot: RecordingDocumentState? = null
    private val published = atomic<RecordingDocumentState?>(null)

    /** Pure memory snapshot for service polling and prompt close; never waits for registry IO. */
    fun cachedState(): RecordingDocumentState? = published.value

    fun state(): RecordingDocumentState? = synchronized(lock) {
        if (!loaded) {
            when (val saved = store.read()) {
                RecordingDocumentStoredState.Absent -> snapshot = RecordingDocumentState()
                RecordingDocumentStoredState.Unreadable -> snapshot = null
                is RecordingDocumentStoredState.Present -> { raw = saved.text; snapshot = RecordingDocumentStateCodec.decode(saved.text) }
            }
            loaded = true
            published.value = snapshot
        }
        snapshot
    }
    fun root(id: String): RecordingDocumentRoot? = state()?.roots?.firstOrNull { it.id == id }
    fun entry(location: String): RecordingDocumentEntry? = state()?.entries?.firstOrNull { it.location == location }

    /** A failed/corrupt/unknown-version load is never converted into a successful empty save. */
    fun mutate(expected: RecordingDocumentState, current: () -> Boolean,
        transform: (RecordingDocumentState) -> RecordingDocumentState): Boolean = synchronized(lock) {
        if (state() !== expected || !current()) return@synchronized false
        val next = runCatching { transform(expected) }.getOrNull() ?: return@synchronized false
        val encoded = runCatching { RecordingDocumentStateCodec.encode(next) }.getOrNull() ?: return@synchronized false
        val acknowledged = runCatching {
            store.compareAndWrite(raw, encoded) { snapshot === expected && current() }
        }.getOrDefault(false)
        if (!acknowledged) return@synchronized false
        raw = encoded
        snapshot = next
        published.value = next
        true
    }
    fun replace(expected: RecordingDocumentEntry, next: RecordingDocumentEntry, current: () -> Boolean): Boolean {
        repeat(3) {
            val before = state() ?: return false
            if (before.entries.firstOrNull { it.location == expected.location } != expected || next.location != expected.location) return false
            if (mutate(before, current) { it.copy(entries = it.entries.map { item -> if (item == expected) next else item }) }) return true
            if (state() === before) return false // stable IO/admission failure is not a retry signal
        }
        return false
    }
    fun mutateLatest(current: () -> Boolean, allowed: (RecordingDocumentState) -> Boolean,
        transform: (RecordingDocumentState) -> RecordingDocumentState): Boolean {
        repeat(3) {
            val before = state() ?: return false
            if (!allowed(before)) return false
            if (mutate(before, current, transform)) return true
            if (state() === before) return false
        }
        return false
    }
}
