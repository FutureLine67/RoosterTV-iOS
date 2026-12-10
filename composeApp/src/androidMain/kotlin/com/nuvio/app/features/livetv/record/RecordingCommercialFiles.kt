package com.nuvio.app.features.livetv.record

import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/** Recording-only leaf, deliberately separate from the Calendar's STATE-ledger atomic helper. */
internal object RecordingCommercialFiles {
    internal data class Input(val media: File, val rawInfo: String, val proof: String, val sha256: String)
    private val androidVm get() = System.getProperty("java.vm.name").orEmpty().equals("Dalvik", true)

    private fun directory(rec: LiveTvRecording): File {
        check(File(rec.dir).isAbsolute) { "This recording backend does not expose an owned native file" }
        check(rec.status == RecordingStatus.DONE && rec.durationSec.isFinite() && rec.durationSec > 0 && rec.durationSec < Long.MAX_VALUE / 1000.0)
        check(RecordingCommercialMetadata.sidecarName(rec.fileName) != null)
        check(RecordingPlatform.ownsRecordingDirectory(rec.dir, rec.id)) { "Recording is no longer owned" }
        // A registered app root may have a legitimate Android /data/user/0 alias. Resolve
        // it only after the exact managed-directory proof, then recheck that proof/path.
        val dir = File(rec.dir).canonicalFile
        check(RecordingPlatform.ownsRecordingDirectory(rec.dir, rec.id) && File(rec.dir).canonicalFile == dir)
        return dir
    }
    fun supports(rec: LiveTvRecording): Boolean = runCatching { child(directory(rec), rec.fileName).length() > 0 }.getOrDefault(false)
    private fun child(dir: File, name: String): File = File(dir, name).also {
        check(it.parentFile == dir && it.absoluteFile == it.canonicalFile) { "Linked recording file" }
        regularProof(it)
    }
    private fun regularProof(file: File): String = if (androidVm) {
        val stat = Os.lstat(file.absolutePath)
        check(OsConstants.S_ISREG(stat.st_mode) && !OsConstants.S_ISLNK(stat.st_mode)) { "Recording file is not regular" }
        "${stat.st_dev}:${stat.st_ino}:${stat.st_size}:${stat.st_mtime}:${stat.st_ctime}"
    } else JvmCommercialFiles.proof(file)

    private fun infoMatches(rec: LiveTvRecording, raw: String): Boolean {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return false
        fun number(name: String) = (obj[name] as? JsonPrimitive)?.takeUnless { it.isString }
        val duration = number("durationSec")?.doubleOrNull ?: return false
        return obj["id"] == JsonPrimitive(rec.id) && number("startedAtMs")?.longOrNull == rec.startedAtMs &&
            obj["status"] == JsonPrimitive(RecordingStatus.DONE.name) &&
            (obj["fileName"] ?: JsonPrimitive("recording.ts")) == JsonPrimitive(rec.fileName) &&
            duration.isFinite() && duration > 0 && duration == rec.durationSec
    }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private fun bounded(file: File, limit: Int, current: () -> Boolean, job: Job? = null): ByteArray {
        check(current())
        val proof = regularProof(file)
        val size = file.length()
        check(size in 0..limit.toLong()) { "Recording metadata exceeds its bound" }
        val out = ByteArrayOutputStream(size.toInt())
        FileInputStream(file).use { input ->
            val cancel = job?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { runCatching { input.close() } }
            try {
            val buffer = ByteArray(8192)
            while (true) {
                check(current())
                val count = input.read(buffer)
                if (count < 0) break
                check(out.size() + count <= limit)
                out.write(buffer, 0, count)
            }
            } finally { cancel?.dispose() }
        }
        check(current() && size == out.size().toLong() && regularProof(file) == proof) { "Recording metadata changed" }
        return out.toByteArray()
    }

    suspend fun markers(rec: LiveTvRecording, current: () -> Boolean): List<CommercialBreak> {
        val dir = directory(rec)
        val media = child(dir, rec.fileName)
        val proof = regularProof(media)
        check(media.length() > 0)
        val job = currentCoroutineContext()[Job]
        val info = bounded(child(dir, "info.json"), RecordingCommercialMetadata.MAX_INFO_BYTES, current, job).decodeToString(throwOnInvalidSequence = true)
        check(infoMatches(rec, info))
        val sidecar = File(dir, checkNotNull(RecordingCommercialMetadata.sidecarName(rec.fileName)))
        val edl = if (sidecar.exists()) runCatching {
            bounded(child(dir, sidecar.name), RecordingCommercials.MAX_EDL_BYTES, current, job).decodeToString(throwOnInvalidSequence = true)
        }.getOrNull() else null
        check(current() && regularProof(media) == proof && RecordingPlatform.ownsRecordingDirectory(rec.dir, rec.id))
        val raw = Json.parseToJsonElement(info) as JsonObject
        val binding = raw["phoneCommercialMediaName"]
        val inlineCurrent = binding == null || binding == JsonPrimitive(rec.fileName)
        val playableInfo = if (inlineCurrent) info else JsonObject(raw - "detectedCommercials" - "commercialBreakCount").toString()
        return RecordingCommercialMetadata.forRecording(rec, playableInfo, externalEdl = edl)
    }

    suspend fun input(rec: LiveTvRecording, current: () -> Boolean): Input {
        val dir = directory(rec)
        val media = child(dir, rec.fileName)
        check(media.length() > 0)
        val proof = regularProof(media)
        val info = bounded(child(dir, "info.json"), RecordingCommercialMetadata.MAX_INFO_BYTES, current, currentCoroutineContext()[Job]).decodeToString(throwOnInvalidSequence = true)
        check(infoMatches(rec, info))
        val hash = hash(media, current)
        check(regularProof(media) == proof && current())
        return Input(media, info, proof, hash)
    }

    suspend fun publication(rec: LiveTvRecording, input: Input, edl: String, current: () -> Boolean): RecordingCommercialPublication {
        check(directory(rec) == input.media.parentFile && regularProof(input.media) == input.proof)
        val raw = bounded(child(input.media.parentFile, "info.json"), RecordingCommercialMetadata.MAX_INFO_BYTES, current, currentCoroutineContext()[Job])
            .decodeToString(throwOnInvalidSequence = true)
        check(raw == input.rawInfo && infoMatches(rec, raw))
        val fields = (Json.parseToJsonElement(raw) as JsonObject).toMutableMap()
        val count = RecordingCommercials.edl(edl, (rec.durationSec * 1000).toLong()).size
        fields["commercialScanPending"] = JsonPrimitive(false)
        fields["commercialScanFailed"] = JsonPrimitive(false)
        fields["detectedCommercials"] = JsonPrimitive(edl)
        fields["commercialBreakCount"] = JsonPrimitive(count)
        fields["phoneCommercialMediaName"] = JsonPrimitive(rec.fileName)
        val after = JsonObject(fields).toString()
        check(commercialTextWithin(after, RecordingCommercialMetadata.MAX_INFO_BYTES) && current())
        return RecordingCommercialPublication(raw, after, RecordingCommercialInfo(false, edl, count, false), input.proof, input.sha256)
    }

    /** Caller owns the storage mutex; the monitor is used only for the current() snapshots. */
    suspend fun commit(rec: LiveTvRecording, publication: RecordingCommercialPublication, current: () -> Boolean): Boolean = runCatching {
        check(current() && infoMatches(rec, publication.before) && infoMatches(rec, publication.after))
        val before = Json.parseToJsonElement(publication.before) as JsonObject
        val after = Json.parseToJsonElement(publication.after) as JsonObject
        val keys = setOf("commercialScanPending", "commercialScanFailed", "detectedCommercials", "commercialBreakCount", "phoneCommercialMediaName")
        check(before.filterKeys { it !in keys } == after.filterKeys { it !in keys } &&
            RecordingCommercialMetadata.fromObject(after) == publication.info && after["phoneCommercialMediaName"] == JsonPrimitive(rec.fileName))
        val dir = directory(rec)
        val media = child(dir, rec.fileName)
        check(regularProof(media) == publication.mediaProof)
        check(hash(media, current) == publication.mediaSha256 && regularProof(media) == publication.mediaProof)
        val info = child(dir, "info.json")
        check(bounded(info, RecordingCommercialMetadata.MAX_INFO_BYTES, current).decodeToString(throwOnInvalidSequence = true) == publication.before)
        val temp = File.createTempFile(".commercial-info-", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out -> out.write(publication.after.encodeToByteArray()); out.fd.sync() }
            check(current() && regularProof(media) == publication.mediaProof && RecordingPlatform.ownsRecordingDirectory(rec.dir, rec.id))
            check(bounded(info, RecordingCommercialMetadata.MAX_INFO_BYTES, current).decodeToString(throwOnInvalidSequence = true) == publication.before)
            if (androidVm) Os.rename(temp.absolutePath, info.absolutePath) else JvmCommercialFiles.replace(temp, info)
            true
        } finally { temp.delete() }
    }.getOrElse { currentCoroutineContext().ensureActive(); false }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun hash(file: File, current: () -> Boolean): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val cancel = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { runCatching { input.close() } }
            try {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                check(current())
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
            } finally { cancel?.dispose() }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Host-only lazy object. Android uses lstat and POSIX rename on every supported API level. */
@android.annotation.SuppressLint("NewApi")
private object JvmCommercialFiles {
    fun proof(file: File): String {
        val attr = java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        check(attr.isRegularFile && !attr.isSymbolicLink)
        return "${attr.fileKey()}:${attr.size()}:${attr.lastModifiedTime()}:${attr.creationTime()}"
    }
    fun replace(from: File, to: File) {
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}
