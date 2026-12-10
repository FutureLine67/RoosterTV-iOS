package com.nuvio.app.features.livetv.record.documents

import android.content.Intent
import android.net.Uri
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingTreeGrantsTest {
    private val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AFixture")
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private class Access : RecordingTreeGrantAccess {
        val flags = mutableMapOf<Uri, Int>()
        val released = mutableListOf<Pair<Uri, Int>>()
        var reference = RecordingTreeReference.UNUSED
        var takes = 0
        var beforePersisted: () -> Unit = {}
        var beforeTake: () -> Unit = {}
        override fun persisted(tree: Uri): Map<Uri, Int> { beforePersisted(); return flags.filterKeys { RecordingTreeGrantGroups.same(it, tree) } }
        override fun take(tree: Uri, flags: Int) { beforeTake(); takes++; this.flags[tree] = (this.flags[tree] ?: 0) or flags }
        override fun release(tree: Uri, flags: Int) {
            released += tree to flags
            this.flags[tree] = (this.flags[tree] ?: 0) and flags.inv()
        }
        override fun references(tree: Uri) = reference
    }
    private class Fixture {
        val access = Access()
        val cleanup = ArrayDeque<() -> Unit>()
        val groups = RecordingTreeGrantGroups(access) { cleanup.addLast(it) }
        fun drain() { while (cleanup.isNotEmpty()) cleanup.removeFirst()() }
    }

    @Test fun twoAbortedOverlappingPickersReleaseTheirSharedNewGrantOnlyAfterBothRetire() {
        val f = Fixture()
        val recording = f.groups.begin(tree)
        val download = f.groups.begin(tree)
        recording.acquire { true }; download.acquire { true }
        recording.close(); f.drain()
        assertEquals(read or write, f.access.flags[tree]); assertTrue(f.access.released.isEmpty())
        download.close(); f.drain()
        assertEquals(listOf(tree to (read or write)), f.access.released)
        assertEquals(0, f.access.flags[tree])
        recording.close(); download.close(); f.drain()
        assertEquals(1, f.access.released.size)
    }

    @Test fun onePublishedDownloadOrRecordingKeepsTheSharedGrantAfterTheOtherAborts() {
        for (firstSucceeds in listOf(false, true)) {
            val f = Fixture()
            val a = f.groups.begin(tree); val b = f.groups.begin(tree)
            a.acquire { true }; b.acquire { true }
            if (firstSucceeds) f.access.reference = RecordingTreeReference.USED
            a.close()
            if (!firstSucceeds) f.access.reference = RecordingTreeReference.USED
            b.close(); f.drain()
            assertEquals(read or write, f.access.flags[tree]); assertTrue(f.access.released.isEmpty())
        }
    }

    @Test fun abortPreservesOriginalReadPermissionEvenIfProviderCanonicalizesTheUri() {
        val f = Fixture()
        val alias = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AFixture/document/primary%3AFixture")
        f.access.flags[alias] = read
        val token = f.groups.begin(tree)
        token.acquire { true }
        f.access.flags.remove(alias)
        token.close(); f.drain()
        assertEquals(listOf(tree to write), f.access.released)
        assertEquals(read, f.access.flags[tree])
    }

    @Test fun replacementWaitsForOldRetirementWithoutBlockingOtherOwnersClose() {
        val f = Fixture()
        f.groups.begin(tree).also { it.acquire { true }; it.close() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val started = CountDownLatch(1)
            val next = executor.submit<RecordingTreeGrantGroups.Token> { started.countDown(); f.groups.begin(tree) }
            assertTrue(started.await(1, TimeUnit.SECONDS))
            f.drain() // completes old retirement before a new original snapshot is captured
            val replacement = next.get(1, TimeUnit.SECONDS)
            replacement.acquire { true }; replacement.close(); f.drain()
            assertEquals(listOf(tree to (read or write), tree to (read or write)), f.access.released)
        } finally { executor.shutdownNow() }
    }

    @Test fun staleAcquisitionRollsBackOnlyNewFlagsAndUnknownReferencesPreserveAccess() {
        val f = Fixture()
        f.access.flags[tree] = read
        var checks = 0
        val token = f.groups.begin(tree)
        assertEquals(RecordingDocumentDenial.CHANGED,
            assertFailsWith<RecordingDocumentException> { token.acquire { ++checks == 1 } }.reason)
        token.close(); f.drain()
        assertEquals(read, f.access.flags[tree])
        val unknown = f.groups.begin(tree).also { it.acquire { true } }
        f.access.reference = RecordingTreeReference.UNKNOWN
        unknown.close(); f.drain()
        assertEquals(read or write, f.access.flags[tree]); assertEquals(1, f.access.released.size)
    }

    @Test fun unrelatedTreesAreNeverOneGrantGroup() {
        val other = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AOther")
        val f = Fixture()
        val a = f.groups.begin(tree).also { it.acquire { true } }
        val b = f.groups.begin(other).also { it.acquire { true } }
        a.close(); f.drain()
        assertEquals(0, f.access.flags[tree]); assertEquals(read or write, f.access.flags[other])
        b.close(); f.drain()
        assertEquals(2, f.access.released.size)
    }

    @Test fun heldOriginalPermissionReadNeverBlocksAnotherTokensClose() {
        val f = Fixture()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        f.access.beforePersisted = { entered.countDown(); check(release.await(2, TimeUnit.SECONDS)) }
        try {
            val creating = executor.submit<RecordingTreeGrantGroups.Token> { f.groups.begin(tree) }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            val other = f.groups.begin(tree)
            executor.submit { other.close() }.get(1, TimeUnit.SECONDS)
            assertTrue(f.cleanup.isEmpty()); assertTrue(f.access.released.isEmpty())
            release.countDown()
            val original = creating.get(1, TimeUnit.SECONDS)
            f.access.beforePersisted = {}
            original.close(); f.drain()
            assertTrue(f.access.released.isEmpty())
        } finally { release.countDown(); executor.shutdownNow() }
    }

    @Test fun heldTakeKeepsItsIoOwnershipAfterBothUiTokensClosePromptly() {
        val f = Fixture()
        val a = f.groups.begin(tree); val b = f.groups.begin(tree)
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        f.access.beforeTake = { entered.countDown(); check(release.await(2, TimeUnit.SECONDS)) }
        try {
            val taking = executor.submit<RecordingDocumentDenial?> {
                try { a.acquire { true }; null } catch (error: RecordingDocumentException) { error.reason }
            }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            executor.submit { a.close(); b.close() }.get(1, TimeUnit.SECONDS)
            assertTrue(f.cleanup.isEmpty()); assertTrue(f.access.released.isEmpty())
            release.countDown()
            assertEquals(RecordingDocumentDenial.CHANGED, taking.get(1, TimeUnit.SECONDS))
            f.drain()
            assertEquals(listOf(tree to (read or write)), f.access.released)
        } finally { release.countDown(); executor.shutdownNow() }
    }
}
