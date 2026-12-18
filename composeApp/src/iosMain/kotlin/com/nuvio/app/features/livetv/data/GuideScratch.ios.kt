package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.EpgAssignment
import com.nuvio.app.features.livetv.model.EpgProgram
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.Foundation.NSTemporaryDirectory
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.fwrite
import platform.posix.unlink
import kotlin.uuid.Uuid

internal actual fun guideHeadroomBytes(): Long =
    com.nuvio.app.core.ui.AppHeadroomBridge.provider?.availableBytes() ?: 0L

internal actual fun openGuideScratch(): GuideScratch? = IosGuideScratch()

// Unlink immediately so even a jetsam during import leaves no scratch file behind.
// One sequential rebuild owns the handle. Only offsets and lengths survive between channels.
@OptIn(ExperimentalForeignApi::class)
private class IosGuideScratch : GuideScratch {
    private val file = run {
        val path = "${NSTemporaryDirectory()}/guide-${Uuid.random()}"
        val handle = fopen(path, "w+b") ?: error("Couldn't create temporary guide file")
        if (unlink(path) != 0) {
            fclose(handle)
            error("Couldn't unlink temporary guide file")
        }
        handle
    }
    private var end = 0L

    override fun save(rows: List<EpgProgram>): GuideSchedule {
        val bytes = Json.encodeToString(rows).encodeToByteArray()
        val offset = end
        val length = bytes.size
        check(fseek(file, offset, SEEK_SET) == 0)
        bytes.usePinned {
            check(fwrite(it.addressOf(0), 1u, length.convert(), file).toInt() == length) {
                "Couldn't write temporary guide file"
            }
        }
        end += length
        return GuideSchedule { read(offset, length) }
    }

    private fun read(offset: Long, length: Int): List<EpgProgram> {
        check(fseek(file, offset, SEEK_SET) == 0)
        val bytes = ByteArray(length)
        bytes.usePinned {
            check(fread(it.addressOf(0), 1u, length.convert(), file).toInt() == length) {
                "Couldn't read temporary guide file"
            }
        }
        return Json.decodeFromString(bytes.decodeToString(throwOnInvalidSequence = true))
    }

    override fun commit(fingerprint: String, schedules: Map<String, GuideSchedule>, auto: Map<String, EpgAssignment>) =
        EpgStore.replaceStaged(fingerprint, schedules, auto)

    override fun close() {
        fclose(file)
    }
}
