package com.nuvio.app.features.livetv.ondemand

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class RollingOnDemandQueueTest {
    @Test
    fun publishesFastCopiesAndStartsNewWorkWhileTheFirstCopyIsPending() = runTest {
        val started = mutableListOf<Int>()
        val delivered = mutableListOf<Int>()
        val release = List(3) { CompletableDeferred<Unit>() }
        val search = launch {
            RollingOnDemandQueue(2).resolve(listOf(0, 1, 2), portalKey = { null }) { index ->
                started += index
                release[index].await()
                index
            }.collect { delivered += it.value }
        }

        runCurrent()
        assertEquals(listOf(0, 1), started)
        release[1].complete(Unit)
        runCurrent()
        assertEquals(listOf(1), delivered)
        assertEquals(listOf(0, 1, 2), started)

        release[2].complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 2), delivered)
        release[0].complete(Unit)
        search.join()
        assertEquals(listOf(1, 2, 0), delivered)
    }

    @Test
    fun keepsOnePortalSerialWithoutHoldingTheOtherWorker() = runTest {
        val first = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        val delivered = mutableListOf<Int>()
        val search = launch {
            RollingOnDemandQueue(2).resolve(listOf(0, 1, 2), portalKey = { if (it < 2) "portal" else null }) { index ->
                started += index
                if (index == 0) first.await()
                index
            }.collect { delivered += it.value }
        }

        runCurrent()
        assertEquals(listOf(0, 2), started)
        assertEquals(listOf(2), delivered)
        first.complete(Unit)
        search.join()
        assertEquals(listOf(0, 2, 1), started)
        assertEquals(setOf(0, 1, 2), delivered.toSet())
    }
}
