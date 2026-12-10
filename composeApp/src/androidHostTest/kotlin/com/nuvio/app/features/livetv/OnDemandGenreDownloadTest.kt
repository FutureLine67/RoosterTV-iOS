package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.ondemand.OnDemandGenreDownload
import com.nuvio.app.features.livetv.testing.OwnedMetadataServer
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandGenreDownloadTest {
    @get:Rule val temporary=TemporaryFolder()

    @Test fun announcedAndChunkedTransfersAreBoundedAndRevalidatedThroughTheSameClient()=runBlocking(Dispatchers.IO){
        val client=OkHttpClient()
        try { MockWebServer().use{server->
            server.enqueue(MockResponse().setBody("x").setHeader("Content-Length",1025))
            assertFailsWith<IOException>{OnDemandGenreDownload(client).get(server.url("/index").toString(),temporary.newFile(),1024,3_000){true}}
            server.enqueue(MockResponse().setChunkedBody("x".repeat(1025),128))
            assertFailsWith<IOException>{OnDemandGenreDownload(client).get(server.url("/index").toString(),temporary.newFile(),1024,3_000){true}}
            repeat(2){assertEquals("no-cache",server.takeRequest(3,TimeUnit.SECONDS)!!.getHeader("Cache-Control"))}
        }} finally {client.dispatcher.cancelAll();client.connectionPool.evictAll()}
    }

    @Test fun cancellationWaitsForBothHeaderAndBodyReadersBeforeOwnedTempCleanup()=runBlocking(Dispatchers.IO){
        for(headers in listOf(false,true)){
            val client=OkHttpClient()
            try {OwnedMetadataServer(headers).use{server->
                val target=temporary.newFile()
                val job=async{try{OnDemandGenreDownload(client).get(server.url,target,4096,8_000){true}}finally{assertTrue(target.delete())}}
                withTimeout(3_000){server.ready.await()}
                withTimeout(3_000){job.cancelAndJoin();server.peerClosed.await()}
                assertFalse(target.exists())
                withTimeout(3_000){while(client.dispatcher.runningCallsCount()!=0)delay(5)}
                assertEquals(0,client.dispatcher.runningCallsCount())
            }} finally {client.dispatcher.cancelAll();client.connectionPool.evictAll()}
        }
    }
}
