package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class AutoSyncIndexedPreparationTest {
    @Test
    fun movieSubtitleProfilesAndCueCopiesRunOffTheCaller() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { caller ->
            runBlocking(caller) {
                val playbackThread = Thread.currentThread()
                val cues = List(2_000) { i ->
                    val at = i * 2_250L
                    SubtitleSyncCue(at, at + 1_110L, "A line of movie dialogue $i")
                }
                val verified = object : AbstractList<SubtitleSyncCue>() {
                    override val size: Int = cues.size
                    override fun get(index: Int): SubtitleSyncCue {
                        assertNotSame(playbackThread, Thread.currentThread())
                        return cues[index]
                    }
                }
                val selection = AutomaticSubtitleSync.prepareIndexedReferences(
                    IndexedEmbeddedTimeline(
                        tracks = listOf(
                            ReferenceTrack("main", "en", verified),
                            ReferenceTrack("forced", "en", verified, label = "Forced"),
                        ),
                        source = "movie fixture",
                        bytesDownloaded = 0L,
                        rangeRequests = 0,
                        loadMs = 0L,
                    ),
                )
                assertEquals("main", selection.primary.single().key)
                assertEquals("forced", selection.forcedFallback.single().key)
                assertEquals(cues, selection.primary.single().cues)
            }
        }
    }
}
