package com.nuvio.app.features.livetv.record

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class AndroidRecordingStorageTest {
    @get:Rule val temporary = TemporaryFolder()
    @Test fun `Android discovery offers only mounted removable app directories with stable ids`() {
        val internal = temporary.newFolder("internal")
        val primary = temporary.newFolder("primary")
        val usb = temporary.newFolder("usb")
        val missing = temporary.newFolder("missing")
        val context = mockk<Context>()
        val manager = mockk<StorageManager>()
        val primaryVolume = mockk<StorageVolume>()
        val usbVolume = mockk<StorageVolume>()
        every { context.filesDir } returns internal
        every { context.getExternalFilesDirs(null) } returns arrayOf(primary, usb, missing, null)
        every { context.getSystemService(Context.STORAGE_SERVICE) } returns manager
        every { manager.getStorageVolume(primary) } returns primaryVolume
        every { manager.getStorageVolume(usb) } returns usbVolume
        every { primaryVolume.isPrimary } returns true
        every { usbVolume.isPrimary } returns false
        every { usbVolume.isRemovable } returns true
        every { usbVolume.uuid } returns "abcd-1234"
        every { usbVolume.getDescription(context) } returns "SD card"
        mockkStatic(Environment::class)
        try {
            every { Environment.getExternalStorageState(primary) } returns Environment.MEDIA_MOUNTED
            every { Environment.getExternalStorageState(usb) } returns Environment.MEDIA_MOUNTED
            every { Environment.getExternalStorageState(missing) } returns Environment.MEDIA_UNMOUNTED
            val choices = AndroidRecordingStorage.choices(context)
            assertEquals(listOf("", "app-volume:ABCD-1234"), choices.map { it.id })
            assertEquals("SD card", choices.last().label)
            assertEquals(java.io.File(usb, "recordings").path, choices.last().root)
            every { Environment.getExternalStorageState(usb) } returns Environment.MEDIA_MOUNTED_READ_ONLY
            assertEquals(listOf(""), AndroidRecordingStorage.choices(context).map { it.id })
        } finally { unmockkStatic(Environment::class) }
    }
}
