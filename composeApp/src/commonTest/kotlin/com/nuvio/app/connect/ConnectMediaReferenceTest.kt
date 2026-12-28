package com.nuvio.app.connect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ConnectMediaReferenceTest {
    private val httpUrl = "http://media.example.com/live/channel.m3u8"

    @Test
    fun accountDesktopHandoffPreservesOriginalHttpUrl() {
        val descriptor = ConnectMediaRules.descriptorFor(
            ConnectMediaSource(httpUrl, mapOf("user-agent" to "Rooster TV")),
            isGuest = false,
            allowHttp = true,
        )
        assertEquals(httpUrl, descriptor.url)
        assertEquals("hls", descriptor.kind)
        assertEquals(mapOf("User-Agent" to "Rooster TV"), descriptor.headers)
    }

    @Test
    fun httpIsNotAllowedForGuestsOrOtherReceivers() {
        for ((guest, allowHttp) in listOf(true to true, false to false, true to false)) {
            assertEquals("UNSUPPORTED_MEDIA", assertFailsWith<ConnectApiException> {
                ConnectMediaRules.descriptorFor(ConnectMediaSource(httpUrl), guest, allowHttp)
            }.code)
        }
    }

    @Test
    fun desktopHttpRejectsPrivateHeadersAndUrlCredentials() {
        for (header in listOf("Authorization", "Cookie", "Referer", "X-Token")) {
            assertFailsWith<ConnectApiException> {
                ConnectMediaRules.descriptorFor(
                    ConnectMediaSource(httpUrl, mapOf(header to "secret")),
                    isGuest = false,
                    allowHttp = true,
                )
            }
        }
        assertFailsWith<ConnectApiException> {
            ConnectMediaRules.descriptorFor(
                ConnectMediaSource("http://user:secret@media.example.com/movie.mp4"), false, true,
            )
        }
    }

    @Test
    fun httpsAndNativeCastRulesStayUnchanged() {
        val httpsUrl = httpUrl.replace("http://", "https://")
        assertEquals(httpsUrl, ConnectMediaRules.descriptorFor(ConnectMediaSource(httpsUrl), true).url)
        assertFailsWith<ConnectApiException> {
            ConnectMediaRules.castRequest(ConnectMediaSource(httpUrl), "Channel", true, 0)
        }
    }
}
