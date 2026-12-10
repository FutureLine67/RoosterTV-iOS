package com.nuvio.app.features.livetv.player

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.AccessDeniedException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class LivePlaylistWriterTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun playlist(version: Int) = "#EXTM3U\n#VERSION:$version\n" + "#EXTINF:4.0,\nsegment.ts\n".repeat(1024) + "#COMPLETE:$version\n"

    @Test fun concurrentReadersSeeOnlyCompleteOldOrNewPlaylistsAcrossAtomicReplacement() {
        val file = File(temporary.root, "index.m3u8")
        LivePlaylistWriter.write(file) { it.write(playlist(0)) }
        val reading = AtomicBoolean(true)
        val reads = AtomicInteger()
        val ready = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        var lastComplete = 0
        var deniedWindowsReplacements = 0
        val reader = thread(name = "playlist-atomic-reader", isDaemon = true) {
            try {
                while (reading.get()) {
                    val text = Files.readString(file.toPath())
                    assertTrue(text.startsWith("#EXTM3U\n#VERSION:"))
                    val version = text.lineSequence().drop(1).first().substringAfter(':').toInt()
                    assertEquals(playlist(version), text)
                    reads.incrementAndGet(); ready.countDown()
                }
            } catch (error: Throwable) { failure.set(error); ready.countDown() }
        }
        try {
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            repeat(150) { version ->
                try {
                    LivePlaylistWriter.write(file) { it.write(playlist(version + 1)) }
                    lastComplete = version + 1
                } catch (denied: AccessDeniedException) {
                    // Windows may deny rename over a file that is open by another handle.
                    // This is a failed publication, never permission to delete/copy the target.
                    if (!System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) throw denied
                    deniedWindowsReplacements++
                    assertEquals(playlist(lastComplete), Files.readString(file.toPath()))
                    assertFalse(File(temporary.root, "index.m3u8.tmp").exists())
                }
            }
        } finally { reading.set(false); reader.join(3_000) }
        assertFalse(reader.isAlive)
        failure.get()?.let { throw AssertionError("A reader observed a missing or partial live playlist", it) }
        assertTrue(reads.get() > 0)
        assertEquals(playlist(lastComplete), Files.readString(file.toPath()))
        if (deniedWindowsReplacements > 0) println("Windows denied $deniedWindowsReplacements atomic replacements while a reader was open; previous complete playlists were retained")
        // Once the reader closes, the same real replacement must succeed, even on Windows.
        LivePlaylistWriter.write(file) { it.write(playlist(151)) }
        assertEquals(playlist(151), Files.readString(file.toPath()))
        assertFalse(File(temporary.root, "index.m3u8.tmp").exists())
    }

    @Test fun aFailedNewManifestWriteKeepsThePreviousCompletePlaylist() {
        val file = File(temporary.root, "index.m3u8")
        LivePlaylistWriter.write(file) { it.write(playlist(1)) }
        try {
            LivePlaylistWriter.write(file) { it.write("#EXTM3U\npartial"); error("Interrupted writer") }
            fail("Interrupted writer unexpectedly published")
        } catch (expected: IllegalStateException) { assertEquals("Interrupted writer", expected.message) }
        assertEquals(playlist(1), Files.readString(file.toPath()))
        assertFalse(File(temporary.root, "index.m3u8.tmp").exists())
    }
}
