package com.nuvio.app.features.livetv.record.documents

import kotlinx.serialization.Serializable

/** Device-private identifiers. A URI/path/name is never authority to resolve one of these. */
internal object RecordingDocumentIds {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val recording = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
    fun nonce(value: String): Boolean = uuid.matches(value)
    fun root(value: String): Boolean = value.startsWith("document-tree:") && nonce(value.removePrefix("document-tree:"))
    fun recording(value: String): Boolean = recording.matches(value)
    fun location(root: String, token: String): String {
        require(RecordingDocumentIds.root(root) && nonce(token))
        return "doc-recording:${root.removePrefix("document-tree:")}:$token"
    }
    fun location(value: String): Pair<String, String>? {
        if (!value.startsWith("doc-recording:")) return null
        val pieces = value.removePrefix("doc-recording:").split(':')
        if (pieces.size != 2 || !nonce(pieces[0]) || !nonce(pieces[1])) return null
        return "document-tree:${pieces[0]}" to pieces[1]
    }
    fun child(value: String): Boolean = value.length in 1..96 && value !in setOf(".", "..") &&
        value.all { it.isLetterOrDigit() && it.code < 128 || it in "._-" }
    fun path(value: String): Pair<String, String>? {
        val split = value.lastIndexOf('/')
        if (split < 0) return null
        val location = value.substring(0, split)
        val name = value.substring(split + 1)
        return if (RecordingDocumentIds.location(location) != null && child(name)) location to name else null
    }
}

internal enum class RecordingDocumentDenial {
    UNREGISTERED, RECONNECT, READ_ONLY, UNSUPPORTED_PROVIDER, NOT_SEEKABLE, UNKNOWN_CAPACITY,
    NO_SPACE, CHANGED, BUSY, INCOMPLETE, TOO_LARGE, UNSUPPORTED_LAYOUT, INVALID_STATE, IO_FAILED,
}

internal class RecordingDocumentException(val reason: RecordingDocumentDenial, cause: Throwable? = null) :
    Exception(reason.name, cause)

@Serializable
internal data class RecordingDocumentRoot(
    val id: String, val treeUri: String, val authority: String, val treeDocumentId: String,
    val namespaceDocumentId: String, val namespaceMarkerId: String, val ownerNonce: String,
    val generation: Long, val label: String, val volumeDevice: Long,
) {
    fun valid(): Boolean = RecordingDocumentIds.root(id) && RecordingDocumentIds.nonce(ownerNonce) &&
        generation > 0 && treeUri.length in 1..4096 && authority.length in 1..256 && label.length <= 256 &&
        listOf(treeDocumentId, namespaceDocumentId, namespaceMarkerId).all { it.length in 1..4096 } &&
        setOf(treeDocumentId, namespaceDocumentId, namespaceMarkerId).size == 3
}

@Serializable
internal data class RecordingDocumentPart(val documentId: String, val bytes: Long, val sha256: String,
    val device: Long, val inode: Long) {
    fun valid(): Boolean = documentId.length in 1..4096 && bytes in 0..RecordingDocumentMedia.PART_BYTES &&
        inode > 0 && (sha256.isEmpty() || Regex("[0-9a-f]{64}").matches(sha256))
}

@Serializable
internal data class RecordingDocumentText(val name: String, val documentId: String, val generation: Long, val sha256: String) {
    fun valid(): Boolean = RecordingDocumentIds.child(name) && documentId.length in 1..4096 && generation > 0 &&
        Regex("[0-9a-f]{64}").matches(sha256)
}

@Serializable
internal data class RecordingDocumentPending(val name: String, val documentId: String, val device: Long,
    val inode: Long, val bytes: Int, val sha256: String) {
    fun valid(): Boolean = RecordingDocumentIds.child(name) && documentId.length in 1..4096 && inode > 0 &&
        bytes in 0..1024 * 1024 && Regex("[0-9a-f]{64}").matches(sha256)
}

@Serializable
internal data class RecordingDocumentMedia(val name: String, val parts: List<RecordingDocumentPart>, val complete: Boolean) {
    val bytes: Long get() = parts.sumOf { it.bytes }
    fun valid(): Boolean = RecordingDocumentIds.child(name) && parts.size <= MAX_PARTS && parts.all { it.valid() } &&
        parts.map { it.documentId }.distinct().size == parts.size &&
        (!complete || parts.isNotEmpty() && parts.all { it.sha256.length == 64 })
    companion object {
        // Conservative physical parts below FAT32's maximum; media bytes remain one logical stream.
        const val PART_BYTES = 1024L * 1024 * 1024
        const val MAX_PARTS = 256
    }
}

internal enum class RecordingDocumentPhase { CAPTURING, COMPLETE, RECOVERY_REQUIRED, COPYING, PUBLISHED, DELETING }

@Serializable
internal data class RecordingDocumentEntry(
    val rootId: String, val rootGeneration: Long, val token: String, val recordingId: String, val startedAtMs: Long,
    val directoryId: String, val markerId: String, val metadataId: String, val metadataGeneration: Long,
    val media: List<RecordingDocumentMedia>, val phase: RecordingDocumentPhase,
    val metadataSha256: String, val texts: List<RecordingDocumentText> = emptyList(),
    val retired: List<RecordingDocumentText> = emptyList(),
    val pending: List<RecordingDocumentPending> = emptyList(),
    val retiredMedia: List<RecordingDocumentMedia> = emptyList(),
) {
    val location: String get() = RecordingDocumentIds.location(rootId, token)
    val documentIds: List<String> get() = listOf(directoryId, markerId, metadataId) +
        (media + retiredMedia).flatMap { it.parts }.map { it.documentId } + texts.map { it.documentId } + retired.map { it.documentId } + pending.map { it.documentId }
    fun valid(): Boolean = RecordingDocumentIds.root(rootId) && rootGeneration > 0 && RecordingDocumentIds.nonce(token) &&
        RecordingDocumentIds.recording(recordingId) && startedAtMs > 0 && metadataGeneration > 0 &&
        listOf(directoryId, markerId, metadataId).all { it.length in 1..4096 } && media.size <= 16 &&
        media.all { it.valid() } && media.map { it.name }.distinct().size == media.size &&
        media.flatMap { it.parts }.map { it.documentId }.distinct().size == media.sumOf { it.parts.size } &&
        Regex("[0-9a-f]{64}").matches(metadataSha256) && texts.size <= 32 && texts.all { it.valid() } &&
        retired.size <= 1024 && retired.all { it.valid() } && texts.map { it.name }.distinct().size == texts.size &&
        pending.size <= 32 && pending.all { it.valid() } && retiredMedia.size <= 16 &&
        retiredMedia.all { it.valid() && it.complete } && retiredMedia.sumOf { it.parts.size } <= 1024 &&
        documentIds.size <= 8192 && documentIds.distinct().size == documentIds.size
}

/** A preference between freshly verified candidates, never authority to resolve a stored path. */
@Serializable
internal data class RecordingDocumentSelection(val recordingId: String, val startedAtMs: Long, val location: String) {
    fun valid() = RecordingDocumentIds.recording(recordingId) && startedAtMs > 0 && location.length in 1..4096 &&
        (!location.startsWith("doc-") || RecordingDocumentIds.location(location) != null)
}

@Serializable
internal data class RecordingDocumentState(val version: Int = 1, val roots: List<RecordingDocumentRoot> = emptyList(),
    val entries: List<RecordingDocumentEntry> = emptyList(), val selected: List<RecordingDocumentSelection> = emptyList()) {
    fun valid(): Boolean = version == 1 && roots.size <= 8 && roots.all { it.valid() } &&
        roots.map { it.id }.distinct().size == roots.size && entries.size <= 512 && entries.all { it.valid() } &&
        entries.map { it.location }.distinct().size == entries.size &&
        selected.size <= 512 && selected.all { it.valid() } &&
        selected.map { it.recordingId to it.startedAtMs }.distinct().size == selected.size &&
        entries.flatMap { entry -> entry.documentIds.map { entry.rootId to it } }.let { it.distinct().size == it.size } && entries.all { entry ->
            roots.any { it.id == entry.rootId && it.generation == entry.rootGeneration }
        }
}

internal data class RecordingDocumentBusy(
    val recording: Boolean = false, val writer: Boolean = false, val playing: Boolean = false,
    val moving: Boolean = false, val optimizing: Boolean = false, val uploading: Boolean = false,
    val scanning: Boolean = false, val protected: Boolean = false,
) {
    val any: Boolean get() = recording || writer || playing || moving || optimizing || uploading || scanning || protected
}

internal object RecordingDocumentAdmission {
    fun destructive(entry: RecordingDocumentEntry, busy: RecordingDocumentBusy, current: Boolean,
        verified: Boolean): RecordingDocumentDenial? = when {
        !current || !verified -> RecordingDocumentDenial.CHANGED
        busy.any -> RecordingDocumentDenial.BUSY
        entry.phase != RecordingDocumentPhase.COMPLETE || entry.pending.isNotEmpty() || entry.media.any { !it.complete } -> RecordingDocumentDenial.INCOMPLETE
        else -> null
    }
    fun conversionBudget(originalBytes: Long, internalFree: Long?, destinationFree: Long?, reserve: Long): Boolean {
        if (originalBytes <= 0 || reserve < 0 || internalFree == null || destinationFree == null) return false
        if (originalBytes > (Long.MAX_VALUE - reserve) / 2) return false
        return internalFree >= originalBytes * 2 + reserve && destinationFree >= originalBytes + reserve
    }
}
