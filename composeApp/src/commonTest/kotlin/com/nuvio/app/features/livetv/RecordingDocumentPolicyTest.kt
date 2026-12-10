package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.documents.*
import kotlin.test.*

class RecordingDocumentPolicyTest {
    private val rootId = "document-tree:11111111-1111-4111-8111-111111111111"
    private val token = "22222222-2222-4222-8222-222222222222"
    private val root = RecordingDocumentRoot(rootId, "content://local.documents/tree/opaque", "local.documents", "opaque",
        "namespace", "root-marker", "33333333-3333-4333-8333-333333333333", 1, "Drive", 10)
    private val entry = RecordingDocumentEntry(rootId, 1, token, "recording-1", 1_800_000_000_000,
        "directory", "record-marker", "metadata", 1,
        listOf(RecordingDocumentMedia("recording.ts", listOf(RecordingDocumentPart("part", 7, "a".repeat(64), 10, 9)), true)),
        RecordingDocumentPhase.COMPLETE, "b".repeat(64))
    private val state = RecordingDocumentState(roots = listOf(root), entries = listOf(entry))

    @Test fun runtimeHandlesNeverAcceptUrisPathsNamesOrTraversalAsAuthority() {
        val location = RecordingDocumentIds.location(rootId, token)
        assertEquals(rootId to token, RecordingDocumentIds.location(location))
        assertEquals(location to "info.json", RecordingDocumentIds.path("$location/info.json"))
        for (value in listOf("content://local/tree/opaque", "/storage/USB", "folder:USB/Recordings", rootId.uppercase()))
            assertFalse(RecordingDocumentIds.root(value))
        for (value in listOf("$location/../info.json", "$location/a/b", "$location/", "$location/%2e%2e", "$location/é.json"))
            assertNull(RecordingDocumentIds.path(value))
    }

    @Test fun everyBusyOrUnverifiedIncompleteSourceIsProtectedFromDestructiveWork() {
        assertNull(RecordingDocumentAdmission.destructive(entry, RecordingDocumentBusy(), true, true))
        for (busy in listOf(RecordingDocumentBusy(recording = true), RecordingDocumentBusy(writer = true),
            RecordingDocumentBusy(playing = true), RecordingDocumentBusy(moving = true), RecordingDocumentBusy(optimizing = true),
            RecordingDocumentBusy(uploading = true), RecordingDocumentBusy(scanning = true), RecordingDocumentBusy(protected = true)))
            assertEquals(RecordingDocumentDenial.BUSY, RecordingDocumentAdmission.destructive(entry, busy, true, true))
        assertEquals(RecordingDocumentDenial.CHANGED, RecordingDocumentAdmission.destructive(entry, RecordingDocumentBusy(), false, true))
        assertEquals(RecordingDocumentDenial.CHANGED, RecordingDocumentAdmission.destructive(entry, RecordingDocumentBusy(), true, false))
        assertEquals(RecordingDocumentDenial.INCOMPLETE, RecordingDocumentAdmission.destructive(entry.copy(phase = RecordingDocumentPhase.RECOVERY_REQUIRED), RecordingDocumentBusy(), true, true))
    }

    @Test fun conversionNeedsBothKnownBudgetsWithOverflowSafeOriginalPreservingReserve() {
        assertTrue(RecordingDocumentAdmission.conversionBudget(100, 250, 150, 50))
        assertFalse(RecordingDocumentAdmission.conversionBudget(100, 249, 150, 50))
        assertFalse(RecordingDocumentAdmission.conversionBudget(100, 250, 149, 50))
        assertFalse(RecordingDocumentAdmission.conversionBudget(100, null, 150, 50))
        assertFalse(RecordingDocumentAdmission.conversionBudget(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 50))
    }

    @Test fun privateCodecPreservesExactIdsAndRejectsFutureCorruptDuplicateOrCrossGenerationState() {
        assertEquals(state, RecordingDocumentStateCodec.decode(RecordingDocumentStateCodec.encode(state)))
        assertNull(RecordingDocumentStateCodec.decode("{\"version\":2}"))
        assertNull(RecordingDocumentStateCodec.decode(RecordingDocumentStateCodec.encode(state).dropLast(1) + ",\"future\":true}"))
        assertNull(RecordingDocumentStateCodec.decode("not JSON"))
        assertFalse(state.copy(entries = listOf(entry, entry.copy(token = "44444444-4444-4444-8444-444444444444"))).valid())
        assertFalse(state.copy(entries = listOf(entry.copy(rootGeneration = 2))).valid())
        assertFalse(entry.copy(metadataId = "part").valid())
    }

    @Test fun acknowledgedRegistryCannotPublishFailedStaleOrMalformedDiskState() {
        var disk: String? = null
        var permit = false
        val store = object : RecordingDocumentStateStore {
            override fun read() = disk?.let { RecordingDocumentStoredState.Present(it) } ?: RecordingDocumentStoredState.Absent
            override fun compareAndWrite(expected: String?, next: String, current: () -> Boolean): Boolean {
                if (!permit || expected != disk || !current()) return false
                disk = next; return true
            }
        }
        val registry = RecordingDocumentRegistry(store)
        val before = registry.state()!!
        assertFalse(registry.mutate(before, { true }) { state })
        assertSame(before, registry.state()); assertNull(disk)
        permit = true
        assertFalse(registry.mutate(before, { false }) { state })
        assertTrue(registry.mutate(before, { true }) { state })
        assertEquals(state, registry.state())
        assertFalse(registry.mutate(before, { true }) { RecordingDocumentState() })
        val malformed = RecordingDocumentRegistry(object : RecordingDocumentStateStore {
            override fun read() = RecordingDocumentStoredState.Present("future or corrupt")
            override fun compareAndWrite(expected: String?, next: String, current: () -> Boolean): Boolean = error("must not write")
        })
        assertNull(malformed.state())
    }
}
