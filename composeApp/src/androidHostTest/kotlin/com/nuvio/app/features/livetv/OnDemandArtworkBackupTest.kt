package com.nuvio.app.features.livetv

import android.app.Application
import android.content.Context
import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.sync.LiveTvDriveHttp
import com.nuvio.app.features.livetv.sync.SyncPart
import com.nuvio.app.features.livetv.sync.SyncParts
import kotlinx.serialization.json.*
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnDemandArtworkBackupTest {
    @Before fun initializeRealSyncPreferences() {
        val context: Context = RuntimeEnvironment.getApplication()
        check(context.getSharedPreferences("livetv_drive_sync", Context.MODE_PRIVATE).edit().clear().commit())
        LiveTvDriveHttp.initialize(context)
    }

    private fun store() = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }

    @Test fun explicitArtworkChoiceRoundTripsThroughPortableLookAndManualBackup() {
        val source = store().apply { updateSettings { it.copy(onDemandArtworkSource = "ADDONS") } }
        assertEquals(SyncPart.LOOK, SyncParts.partOf(LiveTvKeys.onDemandArtworkSource))
        val old = SyncParts.isOn(SyncPart.LOOK)
        try {
            SyncParts.set(SyncPart.LOOK,true)
            val target = store()
            target.importFromSync(SyncParts.strip(source.exportForSync()))
            assertEquals("ADDONS", target.currentSettings().onDemandArtworkSource)
            val restored = store()
            restored.importFromBackup(source.exportForBackup())
            assertEquals("ADDONS", restored.currentSettings().onDemandArtworkSource)
            SyncParts.set(SyncPart.LOOK,false)
            assertFalse(SyncParts.strip(source.exportForSync()).containsKey(LiveTvKeys.onDemandArtworkSource))
        } finally { SyncParts.set(SyncPart.LOOK,old) }
    }

    @Test fun oldOrInvalidPayloadCannotResetAnExplicitPhoneChoice() {
        val phone = store().apply { updateSettings { it.copy(onDemandArtworkSource = "PROVIDER") } }
        val before = phone.rawData.value
        for (bad in listOf<JsonElement>(JsonPrimitive("future"), JsonPrimitive(true), JsonPrimitive(1))) {
            assertFailsWith<IllegalArgumentException> {
                phone.importFromSync(buildJsonObject { put(LiveTvKeys.onDemandArtworkSource,buildJsonObject { put("t","str");put("v",bad) }) })
            }
            assertEquals(before, phone.rawData.value)
            assertEquals("PROVIDER",phone.currentSettings().onDemandArtworkSource)
        }
        // A genuinely older backup lacks the new choice. Deliberate new backups
        // include TMDB even when untouched (covered by PhoneParitySettingsTest).
        val older = JsonObject(store().exportForBackup().filterKeys { it != LiveTvKeys.onDemandArtworkSource })
        phone.importFromBackup(older)
        assertEquals("PROVIDER",phone.currentSettings().onDemandArtworkSource)
    }
}
