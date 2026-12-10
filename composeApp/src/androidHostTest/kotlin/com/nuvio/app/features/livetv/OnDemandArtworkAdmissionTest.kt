package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.addons.*
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.stalker.*
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandArtworkAdmissionTest {
    private val profile=MutableStateFlow(1)
    private var settings=LiveTvSettings(onDemandArtworkSource="ADDONS")
    private var user=LiveUserState()
    private var provider=PlaylistSource("same","Provider","",providerKind="stalker",stalker=StalkerConfig("https://example.invalid/c/","00:1A:79:00:00:01"))
    private fun item(source:PlaylistSource=provider)=VodItem("same",VodKind.MOVIE,"1","Film",null,"group","mp4","42",2024,null,0,
        stalker=StalkerStreamRef(StalkerContentKind.VOD,"1","private command",sourceIdentity=StalkerGateway.sourceIdentity(source)))
    @Before fun setup(){
        mockkObject(LiveTvPreferences,OnDemandRepository,AddonRepository,ProfileRepository,ParentalControls)
        every{LiveTvPreferences.activeProfile} returns profile
        every{ProfileRepository.activeProfileId} answers{profile.value}
        every{LiveTvPreferences.currentSettings()} answers{settings}
        every{LiveTvPreferences.currentUserState()} answers{user}
        every{LiveTvPreferences.currentPlaylists()} answers{listOf(provider)}
        every{OnDemandRepository.version} returns MutableStateFlow(1)
        every{AddonRepository.uiState} returns MutableStateFlow(AddonsUiState())
        every{ParentalControls.unlocked} returns MutableStateFlow(emptySet())
    }
    @After fun cleanup(){unmockkObject(ParentalControls,ProfileRepository,AddonRepository,OnDemandRepository,LiveTvPreferences)}

    @Test fun rawSameIdPortalReplacementRetiresTheOldOwnerBeforeAnyDerivedCatalogUpdate(){
        val oldItem=item()
        val old=assertNotNull(OnDemandArtworkRepository.capture(oldItem,1,1,emptyList()))
        provider=provider.copy(stalker=StalkerConfig("https://example.invalid/c/","00:1A:79:00:00:02"))
        assertFalse(OnDemandArtworkRepository.current(old))
        assertNull(OnDemandArtworkRepository.capture(oldItem,1,1,emptyList()))
        val replacement=assertNotNull(OnDemandArtworkRepository.capture(item(),1,1,emptyList()))
        assertNotEquals(old.key,replacement.key)
    }

    @Test fun hiddenProviderCategoryDisableOrProfileChangeRejectTheActualRequestImmediately(){
        val request=assertNotNull(OnDemandArtworkRepository.capture(item(),1,1,emptyList()))
        user=user.copy(hiddenPlaylists=setOf("same"))
        assertFalse(OnDemandArtworkRepository.current(request));assertNull(OnDemandArtworkRepository.capture(item(),1,1,emptyList()))
        user=LiveUserState(vodHiddenCategories=setOf("movie:same:group"))
        assertNull(OnDemandArtworkRepository.capture(item(),1,1,emptyList()))
        user=LiveUserState();settings=settings.copy(onDemandEnabled=false)
        assertNull(OnDemandArtworkRepository.capture(item(),1,1,emptyList()))
        settings=settings.copy(onDemandEnabled=true);profile.value=2
        assertFalse(OnDemandArtworkRepository.current(request));assertNull(OnDemandArtworkRepository.capture(item(),1,1,emptyList()))
    }
}
