package com.nuvio.app.features.livetv

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.testing.OwnedMetadataServer
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandGenreResumeTest {
    @get:Rule val temporary=TemporaryFolder()

    @Test fun cancelledFirstDownloadCanResumeImmediatelyAndAnAppliedFreshIndexDoesNotDownloadAgain()=runBlocking(Dispatchers.IO){
        val app=RuntimeEnvironment.getApplication()
        val files=temporary.newFolder("phone-files")
        val context=object:ContextWrapper(app){override fun getApplicationContext():Context=this;override fun getFilesDir():File=files}
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE items(pl TEXT,kind TEXT,id TEXT,tmdb TEXT,cat TEXT,ad INTEGER,genre TEXT)")
            db.execSQL("CREATE INDEX items_tmdb ON items(kind,tmdb)")
            db.execSQL("CREATE TABLE tidy_genres(pl TEXT,kind TEXT,id TEXT,bit INTEGER,origin INTEGER DEFAULT 0,PRIMARY KEY(pl,kind,id,bit))")
            db.execSQL("INSERT INTO items VALUES('provider','movie','one','42','group',0,NULL)")
            db.execSQL("INSERT INTO tidy_genres VALUES('provider','movie','one',-1,0)")
            OnDemandGenreSql.schema(db)
            val source=PlaylistSource("provider","Provider","https://example.invalid/list")
            val scope=OnDemandTidyScope(1,1,VodKind.MOVIE,null,listOf(source),emptySet(),
                listOf(VodCategory(source.id,VodKind.MOVIE,"group","Films",1)),LiveTvSettings(),LiveUserState(vodTidy=true),emptySet())
            val bytes=ByteArrayOutputStream().also{output->GZIPOutputStream(output).use{it.write("m\t42\t2024\t35\tFilm\n".repeat(1000).toByteArray())}}.toByteArray()
            OwnedMetadataServer().use{stall->MockWebServer().use{server->
                server.enqueue(MockResponse().setBody("{\"made\":42}"))
                server.enqueue(MockResponse().setBody("{\"made\":42}"))
                server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
                val bodyCalls=AtomicInteger()
                val client=OkHttpClient.Builder().addInterceptor{chain->
                    val path=chain.request().url.encodedPath
                    val target=if(path.endsWith("tmdb.tsv.gz")&&bodyCalls.incrementAndGet()==1)stall.url else server.url(path).toString()
                    chain.proceed(chain.request().newBuilder().url(target).build())
                }.build()
                val worker=OnDemandGenreIndexAndroid(context,{db},{client})
                try {
                    val first=async{worker.ensure(scope){true}}
                    withTimeout(3_000){stall.ready.await()}
                    withTimeout(3_000){first.cancelAndJoin();stall.peerClosed.await()}
                    assertFalse(OnDemandGenreSql(db).applied(scope,42))
                    assertTrue(withTimeout(5_000){worker.ensure(scope){true}})
                    assertTrue(OnDemandGenreSql(db).applied(scope,42))
                    val requests=server.requestCount
                    assertFalse(withTimeout(3_000){worker.ensure(scope){true}})
                    assertEquals(requests,server.requestCount);assertEquals(2,bodyCalls.get())
                    assertTrue(File(files,"livetv/genre-index").listFiles().orEmpty().none{it.name.endsWith(".tmp")})
                } finally {
                    client.dispatcher.cancelAll();client.connectionPool.evictAll()
                }
            }}
        }
    }
}
