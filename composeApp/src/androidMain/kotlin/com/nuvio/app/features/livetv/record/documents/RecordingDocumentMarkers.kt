package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*

/** Called on IO inside the existing storage mutex and the actual recording read lease.
 * No C1 join or mutex reentry; document input never claims native detector support. */
internal object RecordingDocumentMarkers {
    suspend fun read(rec: LiveTvRecording, current: () -> Boolean): List<CommercialBreak> {
        if (!RecordingDocumentPlayback.protects(rec.dir) || !current()) return emptyList()
        val context = RecordingPlatform.context() ?: return emptyList()
        val backend = RecordingDocumentsAndroid.backend(context)
        val entry = backend.entry(rec.dir)
        val root = backend.root(entry.rootId)
        val job = currentCoroutineContext()
        fun admitted() = job.isActive && current() && RecordingDocumentPlayback.protects(rec.dir) &&
            backend.registry.cachedState()?.roots?.any { it == root } == true
        RecordingDocumentIoLease(::admitted).use { lease ->
            job.ensureActive(); lease.check()
            val media = entry.media.singleOrNull { it.name == rec.fileName && it.complete } ?: return emptyList()
            if (entry.recordingId != rec.id || entry.startedAtMs != rec.startedAtMs) return emptyList()
            val info = backend.proof.metadata(root, entry, lease)
            backend.proof.inventory(root, entry, lease)
            val name = RecordingCommercialMetadata.sidecarName(rec.fileName)
            val text = entry.texts.singleOrNull { it.name == name }
            val edl = text?.let { tracked ->
                runCatching {
                    val bytes = RecordingDocumentBytes.read(backend.proof.gateway(root), entry.directoryId, tracked.documentId,
                        lease, RecordingCommercials.MAX_EDL_BYTES)
                    if (RecordingDocumentBytes.sha256(bytes) != tracked.sha256) return@runCatching null
                    bytes.decodeToString(throwOnInvalidSequence = true)
                }.getOrNull()
            }
            val raw = Json.parseToJsonElement(info).jsonObject
            val binding = raw["phoneCommercialMediaName"]
            val playable = if (binding == null || binding == JsonPrimitive(rec.fileName)) info
                else JsonObject(raw - "detectedCommercials" - "commercialBreakCount").toString()
            job.ensureActive(); lease.check()
            val fresh = backend.entry(entry.location)
            if (fresh.media.singleOrNull { it.name == rec.fileName } != media ||
                backend.proof.metadata(root, fresh, lease) != info) return emptyList()
            return RecordingCommercialMetadata.forRecording(rec, playable, externalEdl = edl)
        }
    }
}
