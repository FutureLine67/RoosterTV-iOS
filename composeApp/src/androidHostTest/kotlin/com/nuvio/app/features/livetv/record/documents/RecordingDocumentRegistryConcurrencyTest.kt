package com.nuvio.app.features.livetv.record.documents

import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

/** Actual competing threads/latches; cached service polling must never wait for disk ack. */
class RecordingDocumentRegistryConcurrencyTest {
    private fun state(label: String) = RecordingDocumentState(roots = listOf(RecordingDocumentRoot(
        "document-tree:11111111-1111-4111-8111-111111111111", "content://local.documents/tree/picked", "local.documents",
        "picked", "namespace", "marker", "22222222-2222-4222-8222-222222222222", 1, label, 10)))
    private class Store(initial: String?) : RecordingDocumentStateStore {
        val disk = AtomicReference<String?>(initial)
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        val readEntered = CountDownLatch(1)
        val writeEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var blockRead = false
        var blockWrite = false
        var acknowledge = true
        var writeBeforeDeclining = false
        override fun read(): RecordingDocumentStoredState {
            reads.incrementAndGet(); readEntered.countDown()
            if (blockRead) check(release.await(5, TimeUnit.SECONDS))
            return disk.get()?.let { RecordingDocumentStoredState.Present(it) } ?: RecordingDocumentStoredState.Absent
        }
        override fun compareAndWrite(expected: String?, next: String, current: () -> Boolean): Boolean {
            writes.incrementAndGet(); writeEntered.countDown()
            if (blockWrite) check(release.await(5, TimeUnit.SECONDS))
            if (expected != disk.get() || !current()) return false
            if (!acknowledge) { if (writeBeforeDeclining) disk.set(next); return false }
            disk.set(next); return true
        }
    }
    private fun closed(executor: java.util.concurrent.ExecutorService, store: Store) {
        store.release.countDown(); executor.shutdownNow()
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
    }

    @Test fun cachedStateDoesNotStartOrWaitForAnInitialBlockedDiskRead() {
        val expected = state("Loaded")
        val store = Store(RecordingDocumentStateCodec.encode(expected)).apply { blockRead = true }
        val registry = RecordingDocumentRegistry(store)
        assertNull(registry.cachedState()); assertEquals(0, store.reads.get())
        val executor = Executors.newFixedThreadPool(2)
        try {
            val loading = executor.submit<RecordingDocumentState?> { registry.state() }
            assertTrue(store.readEntered.await(3, TimeUnit.SECONDS))
            val polling = executor.submit<Boolean> { repeat(1000) { if (registry.cachedState() != null) return@submit false }; true }
            assertTrue(polling.get(500, TimeUnit.MILLISECONDS))
            assertFalse(loading.isDone)
            store.release.countDown()
            assertEquals(expected, loading.get(3, TimeUnit.SECONDS))
            assertEquals(expected, registry.cachedState()); assertEquals(1, store.reads.get())
        } finally { closed(executor, store) }
    }
    @Test fun cachedStateStaysPromptAndOldUntilTheActualPrivateCommitAcknowledges() {
        val store = Store(null).apply { blockWrite = true }
        val registry = RecordingDocumentRegistry(store)
        val before = assertNotNull(registry.state())
        val next = state("Acknowledged")
        val executor = Executors.newFixedThreadPool(2)
        try {
            val writing = executor.submit<Boolean> { registry.mutate(before, { true }) { next } }
            assertTrue(store.writeEntered.await(3, TimeUnit.SECONDS))
            val polling = executor.submit<Boolean> { repeat(1000) { if (registry.cachedState() !== before) return@submit false }; true }
            assertTrue(polling.get(500, TimeUnit.MILLISECONDS))
            assertFalse(writing.isDone); assertNull(store.disk.get())
            store.release.countDown()
            assertTrue(writing.get(3, TimeUnit.SECONDS)); assertSame(next, registry.cachedState())
            assertEquals(next, RecordingDocumentStateCodec.decode(assertNotNull(store.disk.get())))
        } finally { closed(executor, store) }
    }
    @Test fun failedBlockedCommitNeverPublishesItsProspectiveSnapshot() {
        val store = Store(null).apply { blockWrite = true; acknowledge = false }
        val registry = RecordingDocumentRegistry(store)
        val before = assertNotNull(registry.state())
        val executor = Executors.newFixedThreadPool(2)
        try {
            val writing = executor.submit<Boolean> { registry.mutate(before, { true }) { state("Rejected") } }
            assertTrue(store.writeEntered.await(3, TimeUnit.SECONDS))
            assertSame(before, executor.submit<RecordingDocumentState?> { registry.cachedState() }.get(500, TimeUnit.MILLISECONDS))
            store.release.countDown()
            assertFalse(writing.get(3, TimeUnit.SECONDS))
            assertSame(before, registry.state()); assertSame(before, registry.cachedState()); assertNull(store.disk.get())
        } finally { closed(executor, store) }
    }
    @Test fun profileRevocationWhileCommitWaitsCannotPublishAfterTheWaitReturns() {
        val store = Store(null).apply { blockWrite = true }
        val current = AtomicBoolean(true)
        val registry = RecordingDocumentRegistry(store)
        val before = assertNotNull(registry.state())
        val executor = Executors.newFixedThreadPool(2)
        try {
            val writing = executor.submit<Boolean> { registry.mutate(before, current::get) { state("Stale") } }
            assertTrue(store.writeEntered.await(3, TimeUnit.SECONDS))
            current.set(false); store.release.countDown()
            assertFalse(writing.get(3, TimeUnit.SECONDS))
            assertSame(before, registry.cachedState()); assertNull(store.disk.get())
        } finally { closed(executor, store) }
    }
    @Test fun competingCommandsFromTheSameSnapshotCannotLoseTheAcknowledgedWinnersUpdate() {
        val store = Store(null).apply { blockWrite = true }
        val registry = RecordingDocumentRegistry(store)
        val before = assertNotNull(registry.state())
        val winner = state("First")
        val loser = state("Second")
        val secondEntered = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<Boolean> { registry.mutate(before, { true }) { winner } }
            assertTrue(store.writeEntered.await(3, TimeUnit.SECONDS))
            val second = executor.submit<Boolean> { secondEntered.countDown(); registry.mutate(before, { true }) { loser } }
            assertTrue(secondEntered.await(3, TimeUnit.SECONDS)); assertFalse(second.isDone)
            store.release.countDown()
            assertTrue(first.get(3, TimeUnit.SECONDS)); assertFalse(second.get(3, TimeUnit.SECONDS))
            assertSame(winner, registry.cachedState()); assertEquals(1, store.writes.get())
            assertEquals(winner, RecordingDocumentStateCodec.decode(assertNotNull(store.disk.get())))
        } finally { closed(executor, store) }
    }
    @Test fun aWrittenButUnacknowledgedDiskValueCannotBecomeCachedAuthorityOrBeOverwrittenByAnOldCommand() {
        val before = state("Before")
        val store = Store(RecordingDocumentStateCodec.encode(before)).apply { acknowledge = false; writeBeforeDeclining = true }
        val registry = RecordingDocumentRegistry(store)
        val initial = assertNotNull(registry.state())
        val tentative = state("Unacknowledged")
        assertFalse(registry.mutate(initial, { true }) { tentative })
        assertSame(initial, registry.cachedState()); assertSame(initial, registry.state())
        assertEquals(tentative, RecordingDocumentStateCodec.decode(assertNotNull(store.disk.get())))
        store.acknowledge = true
        assertFalse(registry.mutate(initial, { true }) { state("Stale overwrite") })
        assertSame(initial, registry.cachedState())
        assertEquals(tentative, RecordingDocumentStateCodec.decode(assertNotNull(store.disk.get())))
    }
}
