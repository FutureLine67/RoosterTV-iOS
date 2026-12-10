package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingRetention
import com.nuvio.app.features.livetv.record.RecordingStatus
import com.nuvio.app.features.livetv.sync.LiveTvDriveSync
import com.nuvio.app.features.livetv.sync.SyncParts
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

class RecordingRetentionTest {
    private val day = 86_400_000L
    private val recording = LiveTvRecording("fixture", "channel", "Channel", null, "Show", startedAtMs = day,
        stopAtMs = day + 1_000, endedAtMs = day + 1_000, status = RecordingStatus.DONE, dir = "/recordings/fixture")
    private fun entry(value: Int) = buildJsonObject { put("t", "i"); put("v", value) }
    private fun store() = LiveTvPreferencesStore().also { it.installPersistence({ null }, {}) }

    @Test fun neverAndUnconfirmedOrChangedInheritedPoliciesDoNotAuthorizeCleanup() {
        for (invalid in listOf(-1, 1, 2, 365, Int.MAX_VALUE)) assertEquals(0, RecordingRetention.normalizedDays(invalid))
        for (days in RecordingRetention.DAYS) {
            assertEquals(0, RecordingRetention.effectiveDays(days, null))
            assertEquals(0, RecordingRetention.effectiveDays(days, -1))
            assertEquals(days, RecordingRetention.effectiveDays(days, days))
        }
        assertEquals(0, RecordingRetention.effectiveDays(7, 3))
        assertEquals(0, RecordingRetention.effectiveDays(0, 3))
    }

    @Test fun ageCutoffUsesFinishedTimeAndNeverDeletesActiveKeptUnknownOrFutureRecordings() {
        val now = 10 * day
        assertTrue(RecordingRetention.expired(recording, 3, now))
        assertFalse(RecordingRetention.expired(recording, 0, now))
        assertFalse(RecordingRetention.expired(recording.copy(keepForever = true), 3, now))
        assertFalse(RecordingRetention.expired(recording.copy(status = RecordingStatus.RECORDING), 3, now))
        assertFalse(RecordingRetention.expired(recording.copy(endedAtMs = 7 * day), 3, now))
        assertFalse(RecordingRetention.expired(recording.copy(endedAtMs = 11 * day), 3, now))
        assertFalse(RecordingRetention.expired(recording.copy(startedAtMs = 0, endedAtMs = null), 3, now))
        assertTrue(RecordingRetention.expired(recording.copy(endedAtMs = null), 3, now))
    }

    @Test fun keepEditPreservesMediaIdentityAndAllForeignMetadataAndOldFilesDefaultToNotKept() {
        val old = JsonObject(recording.toJson().filterKeys { it != "keepForever" } +
            ("foreign" to Json.parseToJsonElement("""{"commercials":[1,2],"future":true}""")))
        assertFalse(LiveTvRecording.fromJson(old, recording.dir)!!.keepForever)
        val kept = Json.parseToJsonElement(RecordingRetention.keepInfo(old.toString(), recording, true)).jsonObject
        assertEquals(old, JsonObject(kept.filterKeys { it != "keepForever" }))
        assertEquals(recording.copy(keepForever = true), LiveTvRecording.fromJson(kept, recording.dir))
        val renamed = com.nuvio.app.features.livetv.record.RecordingRename.info(kept.toString(), recording.copy(keepForever = true), "Renamed")
        assertTrue(LiveTvRecording.fromJson(Json.parseToJsonElement(renamed).jsonObject, recording.dir)!!.keepForever)
    }

    @Test fun staleOrMalformedMetadataNeverAuthorizesADeleteOrOverwritesAKeepChoice() {
        for (changed in listOf(recording.copy(id = "replacement"), recording.copy(startedAtMs = day + 1),
            recording.copy(fileName = "hevc-new.mp4"), recording.copy(title = "Renamed"),
            recording.copy(status = RecordingStatus.RECORDING), recording.copy(keepForever = true))) {
            assertFalse(RecordingRetention.metadataMatches(changed.toJson().toString(), recording))
            assertFailsWith<IllegalStateException> { RecordingRetention.keepInfo(changed.toJson().toString(), recording, true) }
        }
        assertFalse(RecordingRetention.metadataMatches("broken", recording))
        assertFalse(RecordingRetention.metadataMatches(JsonObject(recording.toJson() +
            ("keepForever" to JsonPrimitive("true"))).toString(), recording))
    }

    @Test fun openedPartialAndUnverifiablePlaybackStaysProtectedUntilVerifiedCompletion() {
        assertFalse(RecordingRetention.protectsPlayback(recording, null))
        assertTrue(RecordingRetention.protectsPlayback(recording, RecordingRetention.playback(recording)))
        assertTrue(RecordingRetention.protectsPlayback(recording, RecordingRetention.playback(recording, 60_000, 600_000)))
        assertFalse(RecordingRetention.protectsPlayback(recording, RecordingRetention.playback(recording, 600_000, 600_000, true)))
        assertFalse(RecordingRetention.completed(0, 12_000, false))
        assertTrue(RecordingRetention.completed(11_000, 12_000, false))
        assertTrue(RecordingRetention.protectsPlayback(recording, "broken"))
        assertTrue(RecordingRetention.protectsPlayback(recording, RecordingRetention.playback(recording.copy(startedAtMs = day + 1), 600_000, 600_000, true)))
        assertTrue(RecordingRetention.protectsPlayback(recording, RecordingRetention.playback(recording, 100, 0, true)))
        val malformed = JsonObject(Json.parseToJsonElement(RecordingRetention.playback(recording)).jsonObject +
            ("ended" to JsonPrimitive("true")))
        assertTrue(RecordingRetention.protectsPlayback(recording, malformed.toString()))
    }

    @Test fun deviceAuthorizationNeverExportsOrTransfersThroughRawProfileAliasesOrNestedBackups() = runTest {
        val source = store()
        val key = RecordingRetention.CONFIRMED_DAYS_KEY
        val names = listOf(key, key + "_p2", MobileSetupSettings.LAYOUT + key,
            MobileSetupSettings.LAYOUT + key + "_p2", "tv_setting_v1_live_${key}_p3",
            MobileSetupSettings.PREFIX + key + "_profile_fixture-uuid")
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { source.changes.collect { changes++ } }
        runCurrent()
        val before = changes
        RecordingRetention.configure(source, 3)
        source.edit { data -> names.forEach { data[it] = PrefValue.Int(3) } }
        runCurrent()
        assertEquals(before, changes)
        assertEquals(3, source.currentSettings().recordingKeepDays)
        assertEquals(PrefValue.Int(3), source.rawDevice.value[key])
        source.edit { it[LiveTvKeys.captionsByDefault] = PrefValue.Bool(true) }
        runCurrent()
        assertTrue(changes > before)
        val portable = source.exportForSync()
        names.forEach { assertFalse(it in portable); assertFalse(MobileSetupSettings.isPortableKey(it)) }
        val stale = buildJsonObject {
            put(LiveTvKeys.recordingKeepDays, entry(3))
            put("recording_keep_days", entry(3)) // A TV's policy is foreign metadata, never this phone's choice.
            names.forEach { put(it, entry(3)) }
            put(DeviceSettingsBackupCompatibility.KEY, buildJsonObject {
                put("t", "str"); put("v", buildJsonObject {
                    put("version", 1); put("liveTv", buildJsonObject { names.forEach { put(it, entry(3)) } })
                    put("playback", JsonObject(emptyMap()))
                }.toString())
            })
        }
        val target = store()
        target.importFromSync(stale)
        assertEquals(0, target.currentSettings().recordingKeepDays)
        assertNull(target.rawDevice.value[key])
        assertEquals(0, RecordingRetention.effectiveDays(target.currentSettings().recordingKeepDays, null))
        assertEquals("3", LiveTvBackup.valueOf(target.exportForSync(), "recording_keep_days"))
        target.updateSettings { it.copy(recordingKeepDays = 7) }
        assertEquals("3", LiveTvBackup.valueOf(target.exportForSync(), "recording_keep_days"))
        names.forEach { assertFalse(it in target.rawData.value) }
        assertFalse(DeviceLocalSettingsBackup.forSync(stale).toString().contains(key))
        assertFalse(SyncParts.strip(stale).toString().contains(key))
        assertFalse(SyncParts.keep(JsonObject(emptyMap()), stale).toString().contains(key))
        assertFalse(LiveTvDriveSync.merge(null, portable, stale, false, emptySet()).toString().contains(key))
        target.importFromBackup(JsonObject(stale.filterKeys { it != LiveTvKeys.recordingKeepDays }))
        assertNull(target.rawDevice.value[key])
    }
}
