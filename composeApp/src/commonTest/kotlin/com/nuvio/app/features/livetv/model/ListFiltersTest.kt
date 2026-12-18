package com.nuvio.app.features.livetv.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class ListFiltersTest {
    @Test
    fun returnsTheOriginalListWhenEveryItemPasses() {
        val input = listOf("one", "two", "three")

        assertSame(input, input.filterOrSame { true })
    }

    @Test
    fun allocatesAFilteredListOnlyWhenItemsAreRemoved() {
        val input = listOf("one", "two", "three")
        val filtered = input.filterOrSame { it != "two" }

        assertEquals(listOf("one", "three"), filtered)
        assertNotSame(input, filtered)
        assertEquals(emptyList(), input.filterOrSame { false })
    }
}
