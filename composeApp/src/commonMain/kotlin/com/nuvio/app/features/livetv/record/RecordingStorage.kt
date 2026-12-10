package com.nuvio.app.features.livetv.record

/** A device-private selection, never a remote path or an arbitrary filesystem address. */
internal object RecordingStorageSelection {
    const val NETWORK = "network"
    private val volume = Regex("[A-Za-z0-9][A-Za-z0-9-]{3,79}")
    fun volumeId(uuid: String): String? = uuid.takeIf { volume.matches(it) }?.uppercase()?.let { "app-volume:$it" }
    fun normalize(value: String?): String {
        val raw = value.orEmpty()
        return when {
            raw.isEmpty() || raw == NETWORK -> raw
            com.nuvio.app.features.livetv.record.documents.RecordingDocumentIds.root(raw) -> raw
            raw.startsWith("app-volume:") -> volumeId(raw.removePrefix("app-volume:")).orEmpty()
            else -> ""
        }
    }
}

internal data class RecordingStorageChoice(val id: String, val label: String, val root: String, val freeBytes: Long) {
    val isDevice: Boolean get() = id.isEmpty()
}

internal data class RecordingMoveResult(val destination: String, val sourceRemoved: Boolean,
    /** Both source content and identity were reproved; destination failed before deletion began. */
    val restoreSource: Boolean = false)
