package com.nuvio.app.features.livetv.data

/**
 * Guide files picked on this phone (for providers whose guide link only covers part of the
 * playlist, or who hand out a file instead of a link). A guide made from one has the link
 * "upload:<id>" (the same as a file sent to the TV app from its phone page): the file waits in
 * the guide folder until the guide is next read, then becomes that guide's stored copy.
 */
internal object GuideFiles {
    const val SCHEME = "upload:"
    /** Big enough for a whole-country guide, small enough not to fill a phone. */
    const val MAX_BYTES = 1_000_000_000L

    fun isUpload(url: String): Boolean = url.startsWith(SCHEME)
    fun idOf(url: String): String = url.removePrefix(SCHEME).filter { it.isLetterOrDigit() || it == '-' }
    fun pendingName(id: String): String = "upload_$id.pending"
}
