package com.nuvio.app.features.livetv.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvInitialSetupRetryTest {
    @Test
    fun retriesAnUnavailableSavedSetupAndStopsAfterItRestores() = runTest {
        val attempts = mutableListOf<Long>()
        retryInitialSetupCheck {
            attempts += currentTime
            attempts.size == 3
        }
        assertEquals(listOf(0L, 2_000L, 12_000L), attempts)
    }

    @Test
    fun stopsRetryingWhenTheAccountObserverIsCancelled() = runTest {
        var attempts = 0
        val check = launch {
            retryInitialSetupCheck {
                attempts++
                false
            }
        }
        runCurrent()
        check.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(1, attempts)
    }
}
