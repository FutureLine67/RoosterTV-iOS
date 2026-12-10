package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.testing.OwnedMetadataServer
import io.mockk.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.mockwebserver.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandArtworkHttpTest {
    private val bodies=AtomicInteger()
    private lateinit var client:OkHttpClient
    @Before fun setup(){
        client=OkHttpClient.Builder().eventListener(object:EventListener(){override fun responseBodyStart(call:okhttp3.Call){bodies.incrementAndGet()}})
            .addInterceptor{chain->chain.proceed(chain.request().newBuilder().header("X-Addon-Policy","kept").build())}.build()
        mockkObject(AddonHttpClientProvider);every{AddonHttpClientProvider.get()} returns client
    }
    @After fun cleanup(){client.dispatcher.cancelAll();client.connectionPool.evictAll();unmockkObject(AddonHttpClientProvider)}

    @Test fun announcedOversizeBodyIsRejectedBeforeItIsRead()=runBlocking(Dispatchers.IO){
        MockWebServer().use{server->
            server.enqueue(MockResponse().setBody("{}").setHeader("Content-Length",ON_DEMAND_ARTWORK_RESPONSE_BYTES+1))
            val failure=assertFailsWith<IOException>{fetchScopedAddonArtworkText(server.url("/catalog").toString())}
            assertTrue(failure.message.orEmpty().contains("too large"))
            assertEquals("kept",server.takeRequest(3,TimeUnit.SECONDS)!!.getHeader("X-Addon-Policy"))
            assertEquals(0,client.callTimeoutMillis)
        }
    }

    @Test fun chunkedBodyCannotExceedTheNewArtworkLimit()=runBlocking(Dispatchers.IO){
        MockWebServer().use{server->
            server.enqueue(MockResponse().setChunkedBody("x".repeat(ON_DEMAND_ARTWORK_RESPONSE_BYTES+1),8192))
            assertFailsWith<IOException>{fetchScopedAddonArtworkText(server.url("/catalog").toString())}
            assertEquals(1,server.requestCount)
        }
    }

    @Test fun leavingClosesARealStalledArtworkBodyAndItsOwnedCall()=runBlocking(Dispatchers.IO){
        OwnedMetadataServer().use{server->
            val request=async{fetchScopedAddonArtworkText(server.url)}
            withTimeout(3_000){server.ready.await();while(bodies.get()==0)delay(5)}
            withTimeout(3_000){request.cancelAndJoin();server.peerClosed.await();while(client.dispatcher.runningCallsCount()!=0)delay(5)}
            assertEquals(0,client.dispatcher.runningCallsCount())
        }
    }
}
