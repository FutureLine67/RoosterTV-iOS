package com.nuvio.app.features.livetv.record.documents

/** Frozen adapter seam. The outer Move owns the storage mutex and an awaited C1 reservation.
 * Each implementation resolves only captured owned IDs (or existing proven native roots),
 * preserves raw metadata/sidecars and logical byte order, and performs bounded streaming IO.
 * No method opens providers/network streams outside its owned destination/source stores. */
internal interface RecordingDocumentMoveAccess {
    val source: String
    val destination: String
    val totalBytes: Long
    /** Pure operation/profile/source-selection admission; remains valid after accepted publication. */
    fun isCurrent(): Boolean
    /** Creates privately journaled, non-discoverable incomplete destination. Never deletes source. */
    suspend fun copy(progress: (Long, Long) -> Unit)
    /** Full exact namespace/inventory/content hash + fresh raw metadata proof, not just size. */
    suspend fun verifySource(): Boolean
    suspend fun verifyDestination(): Boolean
    /** Persist the device-private selected-location hint, then invoke exact recorder CAS.
     * On failure, retain source and restore its hint; no destructive work in this method. */
    suspend fun publishDestination(publish: (String) -> Boolean): Boolean
    /** Rechecks source AND destination proofs/current/ownership immediately before first delete.
     * Once called, false can mean partial deletion: never request source fallback afterwards. */
    suspend fun deleteSource(): Boolean
    /** Only an unpublished, still-exactly-owned candidate. Unknown/replaced documents are retained. */
    suspend fun discardUnpublished()
    /** Prompt cancel/close only; caller invokes after actual structured IO/cleanup has retired. */
    fun close()
}
