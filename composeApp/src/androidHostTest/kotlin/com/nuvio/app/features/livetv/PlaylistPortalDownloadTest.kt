package com.nuvio.app.features.livetv

import android.app.Application
import android.content.Context
import com.nuvio.app.features.downloads.DownloadFolder
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.transferAndroidDownload
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.PlaylistDownloadSelection
import com.nuvio.app.features.livetv.ondemand.PlaylistDownloadSource
import com.nuvio.app.features.livetv.ondemand.PlaylistDownloadUnavailableException
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.playlistDownloadSourceAllowed
import com.nuvio.app.features.livetv.ondemand.preparePlaylistDownload
import com.nuvio.app.features.livetv.ondemand.resolvePlaylistDownloadTarget
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy
import com.nuvio.app.features.livetv.stalker.StalkerPlaybackStream
import com.nuvio.app.features.livetv.stalker.stalkerRouteIdentity
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.stalker.StalkerConfig
import com.nuvio.stalker.StalkerContentKind
import com.nuvio.stalker.StalkerMediaAuthorization
import com.nuvio.stalker.StalkerStreamRef
import com.nuvio.vpn.android.VpnPlaybackProtection
import com.nuvio.vpn.core.VpnPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Real download HTTP/lease code with a synthetic portal resolution boundary; no provider account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaylistPortalDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private var source = PlaylistSource("portal", "Portal", "", importVod = true, providerKind = "stalker",
        stalker = StalkerConfig("https://portal.example.invalid/c/", "00:1A:79:00:00:01", "synthetic-user", "synthetic-password"))
    private lateinit var identity: String
    private lateinit var catalogItem: VodItem
    private lateinit var request: PlaylistDownloadSource
    private val profile = MutableStateFlow(1)
    private var user = LiveUserState()
    private var settings = LiveTvSettings()

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        // Match the VPN module's package-private fixture setup without widening production APIs.
        VpnPlaybackProtection::class.java.getDeclaredMethod("initialize", Context::class.java)
            .apply { isAccessible = true }.invoke(null, context)
        VpnPlaybackProtection.setActiveUserProfile(1)
        val settingsClass = Class.forName("com.nuvio.vpn.android.AndroidVpnSettings")
        val vpnSettings = settingsClass.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)
        settingsClass.getDeclaredMethod("save", VpnPreferences::class.java).apply { isAccessible = true }
            .invoke(vpnSettings, VpnPreferences.defaults())
        identity = StalkerGateway.sourceIdentity(source)
        catalogItem = VodItem("portal", VodKind.MOVIE, "movie-1", "Synthetic movie", null, "films", "mp4", null, null, null, 0,
            stalker = StalkerStreamRef(StalkerContentKind.VOD, "movie-1", "ffmpeg synthetic-command", sourceIdentity = identity))
        request = PlaylistDownloadSource(1, catalogItem.uid, sourceIdentity = identity, categoryUid = "movie:portal:films", adult = false)
        mockkObject(LiveTvPreferences, OnDemandRepository, StalkerGateway, ProfileRepository)
        every { ProfileRepository.activeProfileId } returns 1
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.currentPlaylists() } answers { listOf(source) }
        every { LiveTvPreferences.currentSettings() } answers { settings }
        every { LiveTvPreferences.currentUserState() } answers { user }
        coEvery { OnDemandRepository.itemByUid(catalogItem.uid) } answers { catalogItem }
        every { OnDemandRepository.playlist("portal") } answers { source }
        coEvery { OnDemandRepository.isAdult(any()) } returns false
    }

    @After fun cleanup() { unmockkObject(ProfileRepository, StalkerGateway, OnDemandRepository, LiveTvPreferences) }

    private fun download() = DownloadItem("download", "movie", "meta", "movie", "video", "Synthetic movie",
        streamTitle = "Synthetic movie", providerName = "Portal", sourceUrl = request.placeholderUrl,
        fileName = "fixture.mp4", status = DownloadStatus.Downloading, createdAtEpochMs = 1, updatedAtEpochMs = 1,
        folder = DownloadFolder("content://synthetic/tree", "Fixture"), playlistSource = request)

    @Test fun confirmationKeepsOnlyCatalogIdentityAndDoesNotResolveOrOpenThePortal() = runBlocking {
        val prepared = preparePlaylistDownload(catalogItem.uid, null, 1) as PlaylistDownloadSelection.Ready
        assertEquals(request, prepared.playlistSource)
        assertTrue(prepared.url.startsWith("stalker://download/"))
        assertTrue(prepared.headers.isEmpty())
        coVerify(exactly = 0) { StalkerGateway.resolve(any(), any(), any()) }
        val encoded = Json.encodeToString(download())
        for (secret in listOf("synthetic-command", "synthetic-password", "synthetic-user", "Bearer")) assertFalse(secret in encoded)
        assertEquals(request, Json.decodeFromString<DownloadItem>(encoded).playlistSource)
    }

    @Test fun enqueueAndResumeAdmissionRejectProfileSourceHiddenAndLockedChanges() {
        assertTrue(playlistDownloadSourceAllowed(request))
        profile.value = 2
        assertFalse(playlistDownloadSourceAllowed(request))
        profile.value = 1
        source = source.copy(stalker = source.stalker!!.copy(username = "changed"))
        assertFalse(playlistDownloadSourceAllowed(request))
        source = source.copy(stalker = source.stalker!!.copy(username = "synthetic-user"))
        user = user.copy(vodHiddenCategories = setOf(request.categoryUid))
        assertFalse(playlistDownloadSourceAllowed(request))
        user = user.copy(vodHiddenCategories = emptySet(), lockedGroups = setOf("vod:${request.categoryUid}"))
        settings = settings.copy(parentalPin = "1234")
        assertFalse(playlistDownloadSourceAllowed(request))
    }

    @Test fun actualTransferResolvesOnceAtExecutionAndDownloadsOneMediaResponseWithoutAProbe() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val bytes = byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112, 109, 112, 52, 50, -1, 1, 2, 3)
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)).setHeader("Content-Type", "video/mp4"))
            val url = server.url("/newly-resolved.mp4?token=ephemeral").toString()
            val policy = StalkerMediaPolicy(StalkerMediaAuthorization(server.url("/portal.php").toString(),
                mapOf("Authorization" to "Bearer synthetic-token")), stalkerRouteIdentity()) { true }
            coEvery { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) } returns StalkerPlaybackStream(url, emptyMap(), policy)
            val output = transferAndroidDownload(download(), temporary.newFolder(), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertContentEquals(bytes, output.readBytes())
            assertEquals(1, server.requestCount)
            assertEquals("GET", server.takeRequest().method)
            coVerify(exactly = 1) { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) }
        }
    }

    @Test fun retiredTransferLeaseRejectsFurtherCallsAndPermissionChangesRejectReads() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val url = server.url("/video.mp4").toString()
            val policy = StalkerMediaPolicy(StalkerMediaAuthorization(server.url("/portal.php").toString(), emptyMap()), stalkerRouteIdentity()) { true }
            coEvery { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) } returns StalkerPlaybackStream(url, emptyMap(), policy)
            val target = requireNotNull(resolvePlaylistDownloadTarget(download()))
            profile.value = 2
            assertFailsWith<PlaylistDownloadUnavailableException> { target.checkCurrent() }
            profile.value = 1
            target.close()
            assertFailsWith<PlaylistDownloadUnavailableException> { target.calls.newCall(Request.Builder().url(url).build()) }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun downloadRedirectDoesNotForwardPortalAuthorizationToTheCdn() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { portal -> MockWebServer().use { cdn ->
            portal.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/video.mp4")))
            cdn.enqueue(MockResponse().setBody("synthetic body"))
            val url = portal.url("/video.mp4").toString()
            val policy = StalkerMediaPolicy(StalkerMediaAuthorization(portal.url("/portal.php").toString(),
                mapOf("Authorization" to "Bearer synthetic-token", "Cookie" to "synthetic-cookie")), stalkerRouteIdentity()) { true }
            coEvery { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) } returns StalkerPlaybackStream(url, emptyMap(), policy)
            requireNotNull(resolvePlaylistDownloadTarget(download())).use { target ->
                target.calls.newCall(Request.Builder().url(url).build()).execute().use { assertTrue(it.isSuccessful) }
            }
            assertEquals("Bearer synthetic-token", portal.takeRequest().getHeader("Authorization"))
            val redirected = cdn.takeRequest()
            assertEquals(null, redirected.getHeader("Authorization"))
            assertEquals(null, redirected.getHeader("Cookie"))
        } }
    }

    @Test fun executionUsesTheCurrentCatalogCommandRatherThanAQueuedResolvedLink() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            catalogItem = catalogItem.copy(stalker = catalogItem.stalker!!.copy(command = "ffmpeg refreshed-command"))
            val url = server.url("/fresh.mp4?token=transient").toString()
            val policy = StalkerMediaPolicy(StalkerMediaAuthorization(server.url("/portal.php").toString(), emptyMap()), stalkerRouteIdentity()) { true }
            coEvery { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) } returns StalkerPlaybackStream(url, emptyMap(), policy)
            requireNotNull(resolvePlaylistDownloadTarget(download())).use { assertEquals(url, it.url) }
            coVerify(exactly = 1) { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun closingOwnedLeaseCancelsItsBlockedMediaCall() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val url = server.url("/video.mp4").toString()
            val policy = StalkerMediaPolicy(StalkerMediaAuthorization(server.url("/portal.php").toString(), emptyMap()), stalkerRouteIdentity()) { true }
            coEvery { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) } returns StalkerPlaybackStream(url, emptyMap(), policy)
            val target = requireNotNull(resolvePlaylistDownloadTarget(download()))
            val result = async { runCatching { target.calls.newCall(Request.Builder().url(url).build()).execute().close() } }
            assertTrue(server.takeRequest(5, TimeUnit.SECONDS) != null)
            target.close()
            assertTrue(withTimeout(3_000) { result.await() }.exceptionOrNull() is IOException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun profileChangeCancelsBlockedTransferImmediatelyAndReturnsPermanentPermissionDenial() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val url = server.url("/video.mp4").toString()
            val policy = StalkerMediaPolicy(StalkerMediaAuthorization(server.url("/portal.php").toString(), emptyMap()), stalkerRouteIdentity()) { true }
            coEvery { StalkerGateway.resolve("portal", catalogItem.stalker!!, false) } returns StalkerPlaybackStream(url, emptyMap(), policy)
            val result = async { runCatching { transferAndroidDownload(download(), temporary.newFolder(), null,
                onHeaders = { _, _ -> }, onProgress = { _, _ -> }) } }
            assertTrue(server.takeRequest(5, TimeUnit.SECONDS) != null)
            profile.value = 2
            assertTrue(withTimeout(3_000) { result.await() }.exceptionOrNull() is PlaylistDownloadUnavailableException)
            assertEquals(1, server.requestCount)
        }
    }
}
