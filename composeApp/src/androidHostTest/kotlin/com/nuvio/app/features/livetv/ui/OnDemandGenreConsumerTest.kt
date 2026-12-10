package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.record.RecordingOptimizationPlatform
import io.mockk.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandGenreConsumerTest {
    @get:Rule val compose=createComposeRule()
    private val active=mutableStateOf(true)
    private val mounted=mutableStateOf(true)
    private val video=MutableStateFlow(0)
    private val foreground=MutableStateFlow(true)
    private val starts=AtomicInteger();private val stops=AtomicInteger()
    private val lifecycleOwner=object:LifecycleOwner{override val lifecycle=LifecycleRegistry.createUnsafe(this).apply{currentState=Lifecycle.State.RESUMED}}
    private val source=PlaylistSource("provider","Provider","https://example.invalid/list")
    private val scope=OnDemandTidyScope(1,1,VodKind.MOVIE,null,listOf(source),emptySet(),
        listOf(VodCategory(source.id,VodKind.MOVIE,"group","Films",1)),LiveTvSettings(),LiveUserState(vodTidy=true),emptySet())
    @Before fun setup(){
        mockkObject(OnDemandGenreIndex,OnDemandGenreIndexPlatform,OnDemandRepository,VideoPlaying,RecordingOptimizationPlatform)
        every{OnDemandGenreIndexPlatform.available} returns true
        every{OnDemandGenreIndex.updates} returns MutableStateFlow(0L)
        every{VideoPlaying.open} returns video
        every{RecordingOptimizationPlatform.foreground} returns foreground
        val catalog=mockk<OnDemandTidyCatalog>()
        every{catalog.isCurrent(any())} returns true
        every{OnDemandRepository.tidyCatalog} returns catalog
        coEvery{OnDemandGenreIndex.ensure(any(),any(),any())} coAnswers {
            starts.incrementAndGet();try{awaitCancellation()}finally{stops.incrementAndGet()}
        }
    }
    @After fun cleanup(){
        compose.runOnIdle{mounted.value=false};compose.waitForIdle()
        unmockkObject(RecordingOptimizationPlatform,VideoPlaying,OnDemandRepository,OnDemandGenreIndexPlatform,OnDemandGenreIndex)
    }
    private fun show(value:OnDemandTidyScope=scope){compose.setContent{NuvioTheme{
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner,LocalScreenActive provides active.value){
            if(mounted.value){val result=rememberOnDemandGenreIndex(value,listOf("drama"));Text(result.genres.joinToString())}
        }
    }}}
    private fun awaitCount(counter:AtomicInteger,n:Int){compose.waitForIdle();compose.waitUntil(3_000){
        compose.onAllNodesWithText("drama").fetchSemanticsNodes();counter.get()==n
    }}

    @Test fun visibleConsumerStopsForPlaybackBackgroundAndRetainedTabRetirement(){
        show();awaitCount(starts,1)
        compose.runOnIdle{video.value=1};awaitCount(stops,1)
        compose.runOnIdle{video.value=0};awaitCount(starts,2)
        compose.runOnIdle{foreground.value=false};awaitCount(stops,2)
        compose.runOnIdle{foreground.value=true};awaitCount(starts,3)
        compose.runOnIdle{active.value=false};awaitCount(stops,3)
        compose.runOnIdle{mounted.value=false};compose.waitForIdle();assertEquals(3,starts.get())
    }

    @Test fun hidingTheGenreSectionStartsOnlyLocalAdultRepair(){
        show(scope.copy(user=scope.user.copy(vodTidyHidden=setOf(OnDemandTidyParts.GENRES))))
        awaitCount(starts,1)
        coVerify(exactly=1){OnDemandGenreIndex.ensure(any(),any(),false)}
        coVerify(exactly=0){OnDemandGenreIndex.ensure(any(),any(),true)}
    }

    @Test fun unsupportedPlatformKeepsProviderGenresWithoutStartingABulkRequest(){
        every{OnDemandGenreIndexPlatform.available} returns false
        show();compose.waitForIdle()
        compose.onNodeWithText("drama").assertExists()
        assertEquals(0,starts.get())
        coVerify(exactly=0){OnDemandGenreIndex.ensure(any(),any(),any())}
    }
}
