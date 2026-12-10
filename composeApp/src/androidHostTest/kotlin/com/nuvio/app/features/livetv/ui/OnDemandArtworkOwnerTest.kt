package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.addons.*
import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.parental.ParentalControls
import io.mockk.*
import kotlinx.coroutines.*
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
class OnDemandArtworkOwnerTest {
    @get:Rule val compose=createComposeRule()
    private val profile=MutableStateFlow(1)
    private val settings=MutableStateFlow(LiveTvSettings(onDemandArtworkSource="ADDONS"))
    private val active=mutableStateOf(true)
    private val mounted=mutableStateOf(true)
    private val offset=mutableStateOf(0.dp)
    private val calls=AtomicInteger();private val closed=AtomicInteger()
    private val owner=object:LifecycleOwner{override val lifecycle=LifecycleRegistry.createUnsafe(this).apply{currentState=Lifecycle.State.RESUMED}}
    private val provider=PlaylistSource("provider","Provider","https://example.invalid/list")
    private val item=VodItem("provider",VodKind.MOVIE,"one","Film",null,"group","mp4","42",2024,null,0)
    private val visibility=OnDemandArtworkVisibility(true,OnDemandArtworkSource.ADDONS,"",false,emptySet(),emptySet(),emptySet(),emptySet())

    @Before fun setup(){
        mockkObject(LiveTvPreferences,OnDemandRepository,OnDemandArtworkRepository,AddonRepository,ParentalControls,TitleMatchFixes)
        every{LiveTvPreferences.activeProfile} returns profile
        every{LiveTvPreferences.settings} returns settings
        every{LiveTvPreferences.userState} returns MutableStateFlow(LiveUserState())
        every{LiveTvPreferences.playlists} returns MutableStateFlow(listOf(provider))
        every{OnDemandRepository.version} returns MutableStateFlow(1)
        every{AddonRepository.uiState} returns MutableStateFlow(AddonsUiState())
        every{ParentalControls.unlocked} returns MutableStateFlow(emptySet())
        every{TitleMatchFixes.fixes} returns MutableStateFlow(emptyMap())
        every{OnDemandArtworkRepository.capture(any(),any(),any(),any())} answers {
            val p=arg<Int>(1);OnDemandArtworkRequest("profile$p",p,1,item,provider,emptyList(),visibility)
        }
        every{OnDemandArtworkRepository.current(any())} answers {firstArg<OnDemandArtworkRequest>().profile==profile.value}
        coEvery{OnDemandArtworkRepository.resolve(any(),any())} coAnswers {
            calls.incrementAndGet();try{awaitCancellation()}finally{closed.incrementAndGet()}
        }
    }
    @After fun cleanup(){
        compose.runOnIdle{mounted.value=false};compose.waitForIdle()
        unmockkObject(TitleMatchFixes,ParentalControls,AddonRepository,OnDemandArtworkRepository,OnDemandRepository,LiveTvPreferences)
    }
    private fun show(){compose.setContent{NuvioTheme{CompositionLocalProvider(LocalLifecycleOwner provides owner,LocalScreenActive provides active.value){
        if(mounted.value)Box(Modifier.fillMaxSize()){
            val art=rememberVodArtworkCard(item)
            Box(Modifier.offset(y=offset.value).size(100.dp).then(art.modifier)){Text(art.match?.title?:"Poster slot")}
        }
    }}}}
    private fun awaitCount(counter:AtomicInteger,n:Int){
        compose.waitForIdle();compose.waitUntil(3_000){compose.onAllNodesWithText("Poster slot").fetchSemanticsNodes();counter.get()==n}
    }

    @Test fun actualPlacedViewportStartsWorkAndMovingOutOfItCancelsTheOwnedWaiter(){
        offset.value=2000.dp;show();compose.waitForIdle();assertEquals(0,calls.get())
        compose.runOnIdle{offset.value=0.dp};awaitCount(calls,1)
        compose.runOnIdle{offset.value=2000.dp};awaitCount(closed,1)
        compose.runOnIdle{assertEquals(1,calls.get())}
    }

    @Test fun retainedTabAndDisposedOwnerCancelWithoutBackgroundRestart(){
        show();awaitCount(calls,1)
        compose.runOnIdle{active.value=false};awaitCount(closed,1)
        compose.runOnIdle{active.value=true};awaitCount(calls,2)
        compose.runOnIdle{mounted.value=false};awaitCount(closed,2)
        assertEquals(2,calls.get())
    }

    @Test fun aLateOldProfileAnswerCannotReplaceTheNewProfilesArtwork(){
        val release=CompletableDeferred<Unit>()
        coEvery{OnDemandArtworkRepository.resolve(any(),any())} coAnswers {
            val request=firstArg<OnDemandArtworkRequest>();calls.incrementAndGet()
            if(request.profile==1)withContext(NonCancellable){release.await();VodMatch("https://example.invalid/old.jpg","Old artwork","42",1)}
            else VodMatch("https://example.invalid/new.jpg","New artwork","42",1)
        }
        try {
            show();awaitCount(calls,1)
            compose.runOnIdle{profile.value=2}
            compose.waitUntil(3_000){compose.onAllNodesWithText("New artwork").fetchSemanticsNodes().isNotEmpty()}
            release.complete(Unit);compose.waitForIdle()
            compose.onNodeWithText("Old artwork").assertDoesNotExist()
            compose.onNodeWithText("New artwork").assertExists()
        } finally {release.complete(Unit)}
    }
}
