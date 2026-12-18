package com.nuvio.app.core.concurrent

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundRefreshPauseTest {
    @Test
    fun repeatedWarningsExtendThePauseWithoutDroppingWork() = runTest {
        val pause = BackgroundRefreshPause(testScheduler.timeSource)
        assertFalse(pause.active)
        pause.onMemoryWarning()
        val waiting = launch { pause.awaitRecovery() }
        advanceTimeBy(20_000)
        pause.onMemoryWarning()
        advanceTimeBy(29_999)
        assertTrue(waiting.isActive)
        assertTrue(pause.active)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(waiting.isCompleted)
        assertFalse(pause.active)
    }

    @Test
    fun leavingHomeCancelsWaitingWork() = runTest {
        val pause = BackgroundRefreshPause(testScheduler.timeSource)
        pause.onMemoryWarning()
        var ran = false
        val waiting = launch {
            pause.awaitRecovery()
            ran = true
        }
        runCurrent()
        waiting.cancelAndJoin()
        assertFalse(ran)
    }
}
