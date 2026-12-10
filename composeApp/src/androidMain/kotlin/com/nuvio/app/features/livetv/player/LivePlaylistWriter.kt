package com.nuvio.app.features.livetv.player

import java.io.File
import java.io.Writer
import java.util.Locale

/** Serialize each immutable piece once; stream full manifests without a history-sized scratch string. */
internal object LivePlaylistWriter {
    fun entry(durationSec: Double, name: String, discontinuity: Boolean): String = buildString {
        if (discontinuity) append("#EXT-X-DISCONTINUITY\n")
        append("#EXTINF:").append(String.format(Locale.US, "%.3f", durationSec)).append(",\n")
        append(name).append('\n')
    }

    fun write(file: File, content: (Writer) -> Unit) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.bufferedWriter(Charsets.UTF_8).use(content)
            // Readers must see the previous complete playlist or the new one. copyTo with
            // overwrite can delete/truncate the target first, leaving an absent/partial file.
            if (System.getProperty("java.vm.name").orEmpty().equals("Dalvik", ignoreCase = true)) {
                android.system.Os.rename(tmp.absolutePath, file.absolutePath)
            } else JvmPlaylistAtomicReplace.move(tmp, file)
        } finally {
            tmp.delete()
        }
    }
}

/** Loaded only by the host JVM branch. Android API 24+ always uses POSIX rename above;
 * keeping NIO in this separate lazy object avoids resolving its API 26 classes on API 24/25. */
private object JvmPlaylistAtomicReplace {
    @android.annotation.SuppressLint("NewApi") // Host-only Java NIO; never entered by the Android runtime.
    fun move(source: File, destination: File) {
        java.nio.file.Files.move(source.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}
