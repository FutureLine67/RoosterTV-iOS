package com.nuvio.app.features.livetv.record

import android.system.Os
import com.nuvio.app.features.livetv.data.optLong
import com.nuvio.app.features.livetv.data.optString
import com.nuvio.app.features.livetv.data.parseObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

/** Crash recovery covers the interval between committing new metadata and unlinking old media. */
internal class RecordingOptimizationCommit(private val replace: (File, File) -> Unit = { from, to -> Os.rename(from.path, to.path) }) {
    data class Prepared(val output: File, val media: File, val metadata: File, val journal: File, val source: File, val sourceBytes: Long, val sourceModified: Long, val raw: String, val bytes: Long)
    private val journalName = "hevc.transaction.json"

    fun readInfo(dir: File): String = boundedText(File(dir, "info.json"))

    fun prepare(rec: LiveTvRecording, source: File, output: File, original: String, originalBytes: Long, originalModified: Long): Prepared {
        val dir = File(rec.dir).canonicalFile
        require(source.canonicalFile.parentFile == dir && output.canonicalFile.parentFile == dir) { "Conversion files must remain in the recording folder" }
        require(!rec.isRecording && source.name == rec.fileName && source.name != "info.json")
        val raw = parseObject(original)
        require(raw.optString("id") == rec.id && raw.optString("status") == "DONE" && raw.optString("fileName").ifBlank { "recording.ts" } == rec.fileName) { "Recording metadata changed" }
        require(output.isFile && output.length() in 1 until originalBytes) { "Converted recording is not smaller" }
        RandomAccessFile(output, "rw").use { it.fd.sync() }
        val media = File(dir, "hevc-${UUID.randomUUID()}.mp4")
        val metadata = File(dir, "hevc-${UUID.randomUUID()}.info.tmp")
        val bytes = output.length()
        val patched = JsonObject(raw + mapOf("fileName" to JsonPrimitive(media.name), "sizeBytes" to JsonPrimitive(bytes)))
        writeSynced(metadata, patched.toString())
        val journal = File(dir, journalName)
        val record = buildJsonObject {
            put("id", rec.id); put("source", source.name); put("sourceBytes", originalBytes)
            put("output", media.name); put("outputBytes", bytes)
        }
        val temporaryJournal = File(dir, "$journalName.tmp")
        try { writeSynced(temporaryJournal, record.toString()); replace(temporaryJournal, journal) }
        catch (e: Exception) { metadata.delete(); temporaryJournal.delete(); throw e }
        return Prepared(output, media, metadata, journal, source, originalBytes, originalModified, original, bytes)
    }

    /** Called at the serialized recorder/UI publication boundary. Never deletes the old media. */
    fun commit(prepared: Prepared) {
        check(readInfo(prepared.source.parentFile!!) == prepared.raw && prepared.source.length() == prepared.sourceBytes && prepared.source.lastModified() == prepared.sourceModified) { "Recording changed during conversion" }
        check(!prepared.media.exists()) { "Conversion destination already exists" }
        replace(prepared.output, prepared.media)
        try { replace(prepared.metadata, File(prepared.source.parentFile, "info.json")) }
        catch (e: Exception) { prepared.media.delete(); throw e }
    }

    /** True when recovery found a committed HEVC copy, false when it rolled back an uncommitted one. */
    fun recover(rec: LiveTvRecording): Boolean {
        val dir = File(rec.dir).canonicalFile
        val journal = File(dir, journalName)
        val info = parseObject(readInfo(dir))
        check(info.optString("id") == rec.id) { "Conversion recovery does not match this recording" }
        val protected = setOf(rec.fileName, info.optString("fileName").ifBlank { "recording.ts" })
        if (!journal.isFile) {
            cleanupTemporaryFiles(dir, protected)
            return false
        }
        val note = parseObject(boundedText(journal))
        check(note.optString("id") == rec.id) { "Conversion recovery does not match this recording" }
        val sourceName = note.optString("source")
        val outputName = note.optString("output")
        check(sourceName.isNotBlank() && File(sourceName).name == sourceName && sourceName !in setOf("info.json", journalName))
        check(Regex("hevc-[0-9a-fA-F-]+\\.mp4").matches(outputName))
        val source = File(dir, sourceName)
        val output = File(dir, outputName)
        check(source.canonicalFile.parentFile == dir && output.canonicalFile.parentFile == dir)
        return when (info.optString("fileName").ifBlank { "recording.ts" }) {
            outputName -> {
                check(output.isFile && output.length() == note.optLong("outputBytes")) { "Converted recording is missing or changed" }
                if (source.exists()) {
                    check(source.length() == note.optLong("sourceBytes")) { "Original recording changed; it was kept" }
                    if (!source.delete()) throw IOException("HEVC is ready, but the original file could not be removed")
                }
                if (!journal.delete()) throw IOException("Conversion cleanup could not be completed")
                cleanupTemporaryFiles(dir, protected)
                true
            }
            sourceName -> {
                check(source.isFile && source.length() == note.optLong("sourceBytes")) { "Original recording is missing or changed" }
                if (output.exists() && !output.delete()) throw IOException("Uncommitted conversion could not be cleaned up")
                if (!journal.delete()) throw IOException("Conversion cleanup could not be completed")
                cleanupTemporaryFiles(dir, protected)
                false
            }
            else -> throw IOException("Recording changed; conversion recovery left its files untouched")
        }
    }

    fun discard(prepared: Prepared) { prepared.output.delete(); prepared.metadata.delete() }

    @android.annotation.SuppressLint("NewApi") // These export temporaries are only created on API 29+.
    private fun cleanupTemporaryFiles(dir: File, protected: Set<String>) {
        val uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
        val ownedTemporaryName = Regex("hevc-$uuid\\.(?:part\\.mp4|info\\.tmp)")
        for (file in dir.listFiles().orEmpty()) {
            if (file.name in protected || !ownedTemporaryName.matches(file.name) || !file.isFile) continue
            // A leftover is our regular file, never a link or a directory owned by another path.
            if (file.canonicalFile.parentFile != dir || file.canonicalFile != file.absoluteFile || java.nio.file.Files.isSymbolicLink(file.toPath())) continue
            if (!file.delete()) throw IOException("An interrupted conversion's temporary file could not be removed")
        }
    }

    private fun boundedText(file: File): String {
        require(file.length() <= 1024 * 1024) { "Recording metadata is too large" }
        return file.inputStream().use { input ->
            val bytes = ByteArray(1024 * 1024 + 1)
            var size = 0
            while (size < bytes.size) {
                val read = input.read(bytes, size, bytes.size - size)
                if (read < 0) break
                if (read > 0) size += read
            }
            require(size <= 1024 * 1024) { "Recording metadata is too large" }
            bytes.copyOf(size).toString(Charsets.UTF_8)
        }
    }

    private fun writeSynced(file: File, text: String) {
        FileOutputStream(file).use { stream -> stream.write(text.toByteArray(Charsets.UTF_8)); stream.fd.sync() }
    }
}
