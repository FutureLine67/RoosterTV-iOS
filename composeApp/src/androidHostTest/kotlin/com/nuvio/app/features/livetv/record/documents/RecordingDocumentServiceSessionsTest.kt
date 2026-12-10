package com.nuvio.app.features.livetv.record.documents

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RecordingDocumentServiceSessionsTest {
    private class Session(override val sessionId: String) : RecordingDocumentReadSession {
        override val title = "A saved recording"
        var current = true
        var closed = 0
        override fun isCurrent() = current
        override fun close() { current = false; closed++ }
    }
    private fun session(index: Int) = Session("session-number-${index.toString().padStart(4, '0')}")

    @Test fun boundedAdmissionClosesOnlyTheRejectedNewSession() {
        val sessions = RecordingDocumentServiceSessions()
        val one = session(1); val two = session(2); val extra = session(3)
        assertNotNull(sessions.admit(one)); assertNotNull(sessions.admit(two))
        assertNull(sessions.admit(extra)); assertEquals(1, extra.closed)
        assertEquals(0, one.closed); assertEquals(0, two.closed); assertEquals(2, sessions.count())
        sessions.remove(one.sessionId); sessions.remove(two.sessionId)
    }

    @Test fun onlyTheClaimingServiceCanAcknowledgeTheExactLiveEntry() = runTest {
        val sessions = RecordingDocumentServiceSessions(); val input = session(1)
        val entry = assertNotNull(sessions.admit(input)); val owner = Any()
        assertFalse(sessions.acknowledge(entry, owner)); assertFalse(entry.ready.isCompleted)
        assertSame(entry, sessions.claim(input.sessionId, entry.incarnation, owner))
        assertFalse(sessions.acknowledge(entry, Any())); assertFalse(entry.ready.isCompleted)
        assertTrue(sessions.acknowledge(entry, owner)); assertTrue(entry.ready.await())
        sessions.remove(input.sessionId)
    }

    @Test fun canceledPendingEntryClosesBeforeItsNegativeAcknowledgment() = runTest {
        val sessions = RecordingDocumentServiceSessions(); val input = session(1)
        val entry = assertNotNull(sessions.admit(input))
        sessions.remove(input.sessionId, entry)
        assertEquals(1, input.closed); assertFalse(entry.ready.await()); assertEquals(0, sessions.count())
        assertNull(sessions.claim(input.sessionId, entry.incarnation, Any()))
    }

    @Test fun delayedCallbackCannotResurrectOrAcknowledgeANewerSameIdEntry() = runTest {
        val sessions = RecordingDocumentServiceSessions(); val oldInput = session(1)
        val old = assertNotNull(sessions.admit(oldInput)); val owner = Any()
        sessions.claim(oldInput.sessionId, old.incarnation, owner); sessions.remove(oldInput.sessionId, old)
        val replacement = session(1); val next = assertNotNull(sessions.admit(replacement))
        assertNull(sessions.claim(oldInput.sessionId, old.incarnation, owner))
        sessions.removeCommand(oldInput.sessionId, old.incarnation)
        sessions.removeSession(oldInput)
        assertFalse(sessions.acknowledge(old, owner))
        sessions.remove(oldInput.sessionId, old)
        assertTrue(sessions.current(next)); assertFalse(next.ready.isCompleted); assertEquals(0, replacement.closed)
        sessions.remove(replacement.sessionId, next)
    }

    @Test fun stopActionRemovesOnlyItsExactSessionAndPreservesAnotherPlayback() = runTest {
        val sessions = RecordingDocumentServiceSessions(); val owner = Any()
        val one = session(1); val two = session(2)
        val a = assertNotNull(sessions.admit(one)); val b = assertNotNull(sessions.admit(two))
        sessions.claim(one.sessionId, a.incarnation, owner); sessions.claim(two.sessionId, b.incarnation, owner)
        sessions.acknowledge(a, owner); sessions.acknowledge(b, owner)
        sessions.remove(one.sessionId)
        assertEquals(1, one.closed); assertEquals(0, two.closed)
        assertEquals(listOf(b), sessions.snapshot(owner)); assertTrue(sessions.current(b))
        sessions.remove(two.sessionId)
    }

    @Test fun serviceDestructionCannotCloseANewUnclaimedRequest() = runTest {
        val sessions = RecordingDocumentServiceSessions(); val owner = Any()
        val first = session(1); val pending = session(2)
        val initial = assertNotNull(sessions.admit(first)); sessions.claim(first.sessionId, initial.incarnation, owner)
        val next = assertNotNull(sessions.admit(pending))
        sessions.destroy(owner)
        assertEquals(1, first.closed); assertEquals(0, pending.closed)
        assertTrue(sessions.current(next)); assertFalse(next.ready.isCompleted)
        val newOwner = Any(); sessions.claim(pending.sessionId, next.incarnation, newOwner)
        assertTrue(sessions.acknowledge(next, newOwner)); assertTrue(next.ready.await())
        sessions.destroy(newOwner)
    }

    @Test fun duplicateOpaqueIdCannotReplaceAnotherSession() {
        val sessions = RecordingDocumentServiceSessions(); val original = session(1); val duplicate = session(1)
        val entry = assertNotNull(sessions.admit(original))
        assertNull(sessions.admit(duplicate)); assertEquals(1, duplicate.closed)
        assertTrue(sessions.current(entry)); assertEquals(0, original.closed)
        sessions.remove(original.sessionId)
    }

    @Test fun revokedSessionRetiresWithoutStoppingAnotherOwner() = runTest {
        val sessions = RecordingDocumentServiceSessions(); val one = session(1); val two = session(2)
        val a = assertNotNull(sessions.admit(one)); val b = assertNotNull(sessions.admit(two))
        one.current = false; sessions.retireStale()
        assertFalse(a.ready.await()); assertEquals(1, one.closed); assertEquals(0, two.closed)
        assertTrue(sessions.current(b)); sessions.remove(two.sessionId)
    }

    @Test fun unknownOrInvalidSessionsNeverAcquireServiceOwnership() {
        val sessions = RecordingDocumentServiceSessions(); val invalid = Session("short")
        assertNull(sessions.admit(invalid)); assertEquals(1, invalid.closed)
        assertNull(sessions.claim("unknown-session", "unknown-incarnation", Any())); sessions.remove("unknown-session")
        assertEquals(0, sessions.count())
    }
}
