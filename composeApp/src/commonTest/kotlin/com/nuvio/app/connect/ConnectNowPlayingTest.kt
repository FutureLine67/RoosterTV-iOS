package com.nuvio.app.connect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectNowPlayingTest {
    @Test
    fun actionTracksActualReceiverState() {
        assertEquals("play", ConnectCurrentState(state = "paused").playPauseAction)
        for (state in listOf("playing", "opening", "buffering", "recovering")) {
            assertEquals("pause", ConnectCurrentState(state = state).playPauseAction)
        }
        assertNull(ConnectCurrentState(state = "ended").playPauseAction)
        assertNull(ConnectCurrentState().playPauseAction)
    }

    @Test
    fun titleUsesReceiverMetadataAndFallsBackToMediaKind() {
        val current = ConnectCurrentState(content = buildJsonObject { put("kind", "live") })
        assertEquals("Live TV", current.displayTitle)
        assertEquals("News Channel", current.copy(preview = ConnectPreview(title = "News Channel")).displayTitle)
        assertEquals("TV playback", ConnectCurrentState().displayTitle)
    }

    @Test
    fun artworkIsOptionalAndDoesNotExposeStreamCredentials() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString<ConnectPreview>("""{"title":"Movie"}""")
        assertNull(old.artworkUrl)
        val current = json.decodeFromString<ConnectPreview>("""{"title":"Movie","artworkUrl":"https://image.example.com/poster.jpg"}""")
        assertEquals("https://image.example.com/poster.jpg", ConnectIds.artworkUrl(current.artworkUrl))
        for (unsafe in listOf("http://image.example.com/poster.jpg", "https://image.example.com/poster.jpg?token=secret", "https://user:secret@image.example.com/poster.jpg", "https://192.168.1.5/logo.png")) {
            assertNull(ConnectIds.artworkUrl(unsafe))
        }
    }
}
