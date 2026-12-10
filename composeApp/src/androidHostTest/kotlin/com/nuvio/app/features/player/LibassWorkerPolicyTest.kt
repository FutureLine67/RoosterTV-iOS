package com.nuvio.app.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibassWorkerPolicyTest {
    private val twoGiB = 2L shl 30

    @Test
    fun requestOneWorkerForKnownDevicesUpToTwoGiB() {
        for (ram in listOf(1L, 1L shl 30, twoGiB)) {
            val writes = mutableListOf<Triple<String, String, Boolean>>()
            assertTrue(LibassWorkerPolicy.apply(
                physicalRamBytes = { ram },
                getenv = { key ->
                    assertEquals("LIBASS_NO_THREADS", key)
                    null
                },
                setenv = { key, value, overwrite -> writes += Triple(key, value, overwrite) },
            ))
            assertEquals(listOf(Triple("LIBASS_NO_THREADS", "1", false)), writes)
        }
    }

    @Test
    fun leaveUnknownAndLargerDevicesOnAutomaticWorkers() {
        for (ram in listOf(-1L, 0L, twoGiB + 1L, 8L shl 30)) {
            assertFalse(LibassWorkerPolicy.apply(
                physicalRamBytes = { ram },
                getenv = { null },
                setenv = { _, _, _ -> throw AssertionError("Unexpected write for RAM $ram") },
            ))
        }
    }

    @Test
    fun preserveExistingEnvironmentWithoutQueryingRam() {
        for (override in listOf("", "0", "1", "custom")) {
            assertFalse(LibassWorkerPolicy.apply(
                physicalRamBytes = { throw AssertionError("Unexpected RAM query") },
                getenv = { override },
                setenv = { _, _, _ -> throw AssertionError("Existing override was replaced") },
            ))
        }
    }

    @Test
    fun leaveStartupRunningWhenTheEnvironmentOrRamServiceFails() {
        assertFalse(LibassWorkerPolicy.apply(
            physicalRamBytes = { throw AssertionError("Unexpected RAM query") },
            getenv = { throw SecurityException("Cannot read environment") },
            setenv = { _, _, _ -> throw AssertionError("Unexpected write") },
        ))
        assertFalse(LibassWorkerPolicy.apply(
            physicalRamBytes = { throw IllegalStateException("Cannot query RAM") },
            getenv = { null },
            setenv = { _, _, _ -> throw AssertionError("Unexpected write") },
        ))
        assertFalse(LibassWorkerPolicy.apply(
            physicalRamBytes = { twoGiB },
            getenv = { null },
            setenv = { _, _, _ -> throw SecurityException("Cannot set environment") },
        ))
    }
}
