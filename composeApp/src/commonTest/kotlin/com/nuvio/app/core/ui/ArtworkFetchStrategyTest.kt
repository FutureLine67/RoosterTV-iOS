package com.nuvio.app.core.ui

import coil3.Canvas
import coil3.Image
import coil3.decode.DataSource
import coil3.fetch.ImageFetchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ArtworkFetchStrategyTest {
    private val result = ImageFetchResult(
        image = object : Image {
            override val width = 1
            override val height = 1
            override val size = 4L
            override val shareable = true
            override fun draw(canvas: Canvas) = Unit
        },
        isSampled = false,
        dataSource = DataSource.MEMORY,
    )

    @Test
    fun scrollingPastQueuedCardsDropsTheirFetches() = runTest {
        val strategy = ArtworkFetchStrategy()
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        val jobs = List(18) { index ->
            launch {
                strategy.apply("card-$index") {
                    started += index
                    release.await()
                    result
                }
            }
        }
        runCurrent()
        assertEquals(listOf(0, 1, 2, 3), started)
        jobs.subList(4, 17).forEach { it.cancelAndJoin() }
        jobs.first().cancelAndJoin()
        runCurrent()
        assertEquals(listOf(0, 1, 2, 3, 17), started)
        release.complete(Unit)
    }

    @Test
    fun duplicateWaitsAndCanRetryAfterFirstCardLeaves() = runTest {
        val strategy = ArtworkFetchStrategy()
        var started = 0
        val first = launch {
            strategy.apply("poster") {
                started++
                awaitCancellation()
            }
        }
        val next = launch {
            strategy.apply("poster") {
                started++
                result
            }
        }
        runCurrent()
        assertEquals(1, started)
        first.cancelAndJoin()
        next.join()
        assertEquals(2, started)
    }
}
