package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.record.RecordingOptimizationMarker
import com.nuvio.app.features.livetv.record.RecordingOptimizationState
import com.nuvio.app.features.livetv.record.launchRecordingOptimizationWorker
import com.nuvio.app.features.livetv.sync.SyncPart
import com.nuvio.app.features.livetv.sync.SyncParts
import com.nuvio.app.features.livetv.sync.LiveTvDriveSync
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingOptimizationTest {
    private fun store() = object : LiveTvPreferencesStore() { init { installPersistence(load = { null }, save = {}) } }
    private fun entry(value: String) = buildJsonObject { put("t", "str"); put("v", value) }

    @Test fun onlyHevcExplicitlyEnablesConversionAndAutomaticExportDoesNotCarryIt() = runTest {
        val phone = store()
        assertEquals("OFF", phone.currentSettings().recordingOptimization)
        val before = phone.exportForSync()
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { phone.changes.collect { changes++ } }
        runCurrent()
        val initialChanges = changes
        phone.updateSettings { it.copy(recordingOptimization = "HEVC") }
        runCurrent()
        assertEquals(initialChanges, changes)
        assertEquals(before, phone.exportForSync())
        assertFalse(LiveTvKeys.recordingOptimization in phone.exportForSync())
        assertFalse(MobileSetupSettings.LAYOUT + LiveTvKeys.recordingOptimization in phone.rawData.value)
        assertFalse(MobileSetupSettings.isLocalLayout(LiveTvKeys.recordingOptimization, phone.settingDefaults))
        val copy = store()
        copy.importFromSync(phone.exportForSync())
        assertEquals("OFF", copy.currentSettings().recordingOptimization)
        assertFalse(SyncParts.partOf(LiveTvKeys.recordingOptimization) == SyncPart.BEHAVIOR)
        phone.updateSettings { it.copy(recordingOptimization = "AV1") }
        assertEquals("OFF", phone.currentSettings().recordingOptimization)
        runCurrent()
        assertEquals(initialChanges, changes)
        phone.updateSettings { it.copy(captionsByDefault = true) }
        runCurrent()
        assertTrue(changes > initialChanges)
        assertTrue(phone.currentSettings().captionsByDefault)
    }

    @Test fun automaticLegacyAndSparseImportsNeverChangeTheLocalChoiceOrProfileCopies() {
        for (local in listOf("OFF", "HEVC")) for (remote in listOf("OFF", "HEVC", "unknown")) {
            val phone = store()
            phone.updateSettings { it.copy(recordingOptimization = local) }
            phone.edit { it[LiveTvKeys.recordingOptimization + "_p2"] = PrefValue.Str(local) }
            phone.importFromSync(buildJsonObject {
                put(LiveTvKeys.recordingOptimization, entry(remote))
                put(LiveTvKeys.recordingOptimization + "_p2", entry(remote))
                put(MobileSetupSettings.LAYOUT + LiveTvKeys.recordingOptimization, entry(remote))
                put("tv_setting_v1_live_recording_optimization_p3", entry(remote))
                put(LiveTvKeys.captionsByDefault, buildJsonObject { put("t", "b"); put("v", true) })
            })
            assertEquals(local, phone.currentSettings().recordingOptimization)
            assertEquals(PrefValue.Str(local), phone.rawData.value[LiveTvKeys.recordingOptimization + "_p2"])
            assertTrue(phone.currentSettings().captionsByDefault)
            phone.importFromSync(JsonObject(emptyMap()))
            assertEquals(local, phone.currentSettings().recordingOptimization)
            assertEquals(PrefValue.Str(local), phone.rawData.value[LiveTvKeys.recordingOptimization + "_p2"])
        }
    }

    @Test fun portablePlatformAdaptersAndOpaqueTvSnapshotsCannotBypassAutomaticExclusion() {
        val phone = store()
        val alias = MobileSetupSettings.LAYOUT + LiveTvKeys.recordingOptimization + "_p4"
        phone.readPlatformSettings = { mapOf(alias to PrefValue.Str("HEVC"), LiveTvKeys.recordingOptimization to PrefValue.Str("HEVC")) }
        phone.ownsPlatformSetting = { true }
        var native = emptyMap<String, PrefValue>()
        phone.restorePlatformSettings = { native = it }
        phone.importFromSync(store().also { it.updateSettings { s -> s.copy(recordingOptimization = "HEVC") } }.exportForBackup())
        assertEquals("OFF", phone.currentSettings().recordingOptimization)
        assertFalse(native.keys.any(LiveTvKeys::isRecordingOptimizationKey))
        assertTrue(DeviceLocalSettingsBackup.entries(phone.exportForSync()).isEmpty())
        assertFalse(phone.exportForSync().keys.any(LiveTvKeys::isRecordingOptimizationKey))
        assertFalse(MobileSetupSettings.isPortableKey(alias))
    }

    @Test fun syncPartsAndThreeWayMergingDoNotUploadStaleCompressionChoices() {
        val saved = store().also { it.updateSettings { s -> s.copy(recordingOptimization = "HEVC") } }.exportForBackup()
        val legacy = JsonObject(saved + (LiveTvKeys.recordingOptimization + "_p7" to entry("HEVC")))
        for (base in listOf(null, legacy)) {
            val merged = LiveTvDriveSync.merge(base, store().exportForSync(), legacy, false, emptySet())
            assertTrue(DeviceLocalSettingsBackup.entries(merged).isEmpty())
            assertFalse(merged.keys.any(LiveTvKeys::isRecordingOptimizationKey))
        }
        assertTrue(DeviceLocalSettingsBackup.entries(SyncParts.strip(legacy)).isEmpty())
        assertTrue(DeviceLocalSettingsBackup.entries(SyncParts.keep(JsonObject(emptyMap()), legacy)).isEmpty())
    }

    @Test fun automaticDriveSavesKeepThePriorExplicitSnapshotInsteadOfCapturingTheCurrentMode() {
        val prior = store().exportForBackup()
        val phone = store().also { it.updateSettings { s -> s.copy(recordingOptimization = "HEVC") } }
        val saved = DeviceLocalSettingsBackup.keepSaved(phone.exportForSync(), prior)
        assertEquals(entry("OFF"), DeviceLocalSettingsBackup.entries(saved)[LiveTvKeys.recordingOptimization])
        phone.importFromSync(saved)
        assertEquals("HEVC", phone.currentSettings().recordingOptimization)
    }

    @Test fun settingsOnlyBackupCapturesUntouchedOffAndRestoresOverHevc() = runTest {
        val source = store()
        source.importFromSync(buildJsonObject {
            put("device_settings_v1", entry("""{"version":1,"liveTv":{},"playback":{}}"""))
        })
        assertEquals("OFF", source.currentSettings().recordingOptimization)
        val file = exportBackupFileText(source, "fixture", "Fixture", 1L)
        assertTrue(parseBackupFile(file).isSuccess)
        val target = store()
        target.updateSettings { it.copy(recordingOptimization = "HEVC") }
        importBackupFile(file, target) {}.getOrThrow()
        assertEquals("OFF", target.currentSettings().recordingOptimization)
    }

    @Test fun compressionOnlyManualApplyReportsItsChangedKeyAndReloadsOnceWhileAutomaticApplyDoesNeither() = runTest {
        val target = store()
        target.importFromBackup(target.exportForBackup())
        val portable = target.exportForSync()
        val backup = DeviceLocalSettingsBackup.export(portable, emptyMap(), "HEVC")
        var reloads = 0
        val automatic = LiveTvBackupApply.apply(backup, target, { reloads++ })
        assertFalse(automatic.changedAnything)
        assertTrue(automatic.changedKeys.isEmpty())
        assertEquals("OFF", target.currentSettings().recordingOptimization)
        assertEquals(0, reloads)
        val manual = LiveTvBackupApply.apply(backup, target, { reloads++ }, restoreDeviceSettings = true)
        assertTrue(manual.changedAnything)
        assertEquals(setOf(DeviceSettingsBackupCompatibility.KEY), manual.changedKeys)
        assertTrue(manual.changedPlaylists.isEmpty())
        assertEquals("HEVC", target.currentSettings().recordingOptimization)
        assertEquals(portable, target.exportForSync())
        assertEquals(1, reloads)
    }

    @Test fun compressionOnlyFileRestoreReloadsOnceAndAnIdenticalReimportDoesNotReload() = runTest {
        val target = store()
        target.importFromBackup(target.exportForBackup())
        val backup = DeviceLocalSettingsBackup.export(target.exportForSync(), emptyMap(), "HEVC")
        val file = LiveTvBackup.envelope(backup, 1L, "fixture", "Fixture").toString()
        var reloads = 0
        assertTrue(importBackupFile(file, target) { reloads++ }.getOrThrow().changedPlaylists.isEmpty())
        assertEquals("HEVC", target.currentSettings().recordingOptimization)
        assertEquals(1, reloads)
        importBackupFile(file, target) { reloads++ }.getOrThrow()
        assertEquals(1, reloads)
    }

    @Test fun explicitBackupRestoresHevcAndProfileCopiesButAnOldBackupLeavesThemAlone() = runTest {
        val source = store()
        source.updateSettings { it.copy(recordingOptimization = "HEVC") }
        source.edit { it[LiveTvKeys.recordingOptimization + "_p2"] = PrefValue.Str("OFF") }
        val target = store()
        importBackupFile(exportBackupFileText(source, "fixture", "Fixture", 1L), target) {}.getOrThrow()
        assertEquals("HEVC", target.currentSettings().recordingOptimization)
        assertEquals(PrefValue.Str("OFF"), target.rawData.value[LiveTvKeys.recordingOptimization + "_p2"])
        importBackupFile(buildJsonObject { put("device_settings_v1", entry("""{"version":1,"liveTv":{},"playback":{}}""")) }.toString(), target) {}.getOrThrow()
        assertEquals("HEVC", target.currentSettings().recordingOptimization)
    }

    @Test fun explicitLegacySettingsOnlyRestoreKeepsProvidersAndVpnAndContainerWinsConflicts() = runTest {
        val target = store()
        val playlists = LiveTvCodec.encodePlaylists(listOf(PlaylistSource("provider", "Provider", "https://example.test/list.m3u")))
        val vpn = """{"profiles":[]}"""
        target.edit { it[LiveTvKeys.playlists] = PrefValue.Str(playlists); it["vpn_profiles_v1"] = PrefValue.Str(vpn) }
        importBackupFile(buildJsonObject { put(LiveTvKeys.recordingOptimization, entry("HEVC")) }.toString(), target) {}.getOrThrow()
        assertEquals("HEVC", target.currentSettings().recordingOptimization)
        assertEquals(playlists, (target.rawData.value[LiveTvKeys.playlists] as PrefValue.Str).value)
        assertEquals(PrefValue.Str(vpn), target.rawData.value["vpn_profiles_v1"])
        val current = store().exportForBackup()
        target.importFromBackup(JsonObject(current + (LiveTvKeys.recordingOptimization to entry("HEVC"))))
        assertEquals("OFF", target.currentSettings().recordingOptimization)
    }

    @Test fun malformedManualCompressionEntriesCannotEnableOrClearConversion() = runTest {
        val target = store().also { it.updateSettings { s -> s.copy(recordingOptimization = "HEVC") } }
        val invalid = listOf(entry("AV1"), buildJsonObject { put("t", "b"); put("v", false) },
            buildJsonObject { put("t", "str"); put("v", JsonPrimitive(0)) })
        invalid.forEach { value ->
            val file = buildJsonObject {
                put(LiveTvKeys.recordingOptimization, value)
                put("device_settings_v1", entry("""{"version":1,"liveTv":{},"playback":{}}"""))
            }
            importBackupFile(file.toString(), target) {}.getOrThrow()
            assertEquals("HEVC", target.currentSettings().recordingOptimization)
        }
    }

    @Test fun markerRecoversInterruptedConversionAndKeepsTerminalStatesTerminal() {
        val active = RecordingOptimizationMarker.decode(RecordingOptimizationMarker.encode(RecordingOptimizationState("CONVERTING", 77)))!!
        assertTrue(active.pending)
        assertEquals("PENDING", active.phase)
        assertEquals(0, active.progress)
        listOf("DONE", "SKIPPED", "FAILED", "CANCELLED").forEach { phase ->
            assertFalse(RecordingOptimizationMarker.decode(RecordingOptimizationMarker.encode(RecordingOptimizationState(phase)))!!.pending)
        }
        assertNull(RecordingOptimizationMarker.decode("broken"))
        assertNull(RecordingOptimizationMarker.decode("x".repeat(4097)))
        assertNull(RecordingOptimizationMarker.decode("""{"phase":"future"}"""))
    }

    @Test fun playbackOrOffCancelsWorkBeforePausedUploadReleaseAndIdleRestarts() = runTest {
        val idle = MutableStateFlow(false)
        val events = mutableListOf<String>()
        launchRecordingOptimizationWorker(backgroundScope, idle, paused = { events += "paused" }) {
            events += "start"
            try { awaitCancellation() } finally { events += "stopped" }
        }
        runCurrent()
        idle.value = true
        advanceTimeBy(2_001); runCurrent()
        assertEquals(listOf("paused", "start"), events)
        idle.value = false
        runCurrent()
        assertEquals(listOf("paused", "start", "stopped", "paused"), events)
        idle.value = true
        advanceTimeBy(2_001); runCurrent()
        assertEquals("start", events.last())
        assertEquals(2, events.count { it == "start" })
    }

    @Test fun aNewQueueWakeIsHandledEvenWhenIdleStayedTrue() = runTest {
        val idle = MutableSharedFlow<Boolean>(replay = 1)
        var runs = 0
        launchRecordingOptimizationWorker(backgroundScope, idle) { runs++ }
        idle.emit(true)
        advanceTimeBy(2_001); runCurrent()
        assertEquals(1, runs)
        idle.emit(true)
        advanceTimeBy(2_001); runCurrent()
        assertEquals(2, runs)
    }
}
