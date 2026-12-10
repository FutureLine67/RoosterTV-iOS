package com.nuvio.app.features.livetv.record

import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class RecordingCommercialChildTest {
    @get:Rule val temporary = TemporaryFolder()
    @Test fun cancellationDoesNotCompleteUntilTheActualChildHasBeenForcedAndJoined() = runBlocking {
        val process = Child()
        val forceCalled = CountDownLatch(1)
        val allowExit = AtomicBoolean(false)
        val owner = RecordingCommercialChild(process) { forceCalled.countDown(); if (allowExit.get()) process.finish(137) }
        val task = launch(Dispatchers.IO) { owner.await(10_000, { true }, {}) }
        try {
            assertTrue(process.entered.await(3, TimeUnit.SECONDS))
            task.cancel()
            assertTrue(forceCalled.await(3, TimeUnit.SECONDS))
            assertFalse(task.isCompleted)
            assertTrue(process.destroyed.get())
        } finally { allowExit.set(true); withTimeout(3_000) { task.join() } }
        assertEquals(1, process.joined.get())
    }
    @Test fun permissionLossRetiresTheChildBeforeReturningFailure() = runBlocking {
        val process = Child()
        val owner = RecordingCommercialChild(process) { process.finish(137) }
        assertFailsWith<IllegalStateException> { withContext(Dispatchers.IO) { owner.await(10_000, { false }, {}) } }
        assertEquals(1, process.joined.get()); assertTrue(process.destroyed.get())
    }
    @Test fun deadlineFailureKeepsTheSameKillAndJoinContract() = runBlocking {
        val process = Child()
        val owner = RecordingCommercialChild(process) { process.finish(137) }
        assertFailsWith<IllegalStateException> { withContext(Dispatchers.IO) { owner.await(0, { true }, {}) } }
        assertEquals(1, process.joined.get())
    }
    @Test fun normalExitIsObservedAndJoinedWithoutAForceSignal() = runBlocking {
        val process = Child().apply { finish(0) }
        var forced = false
        assertEquals(0, RecordingCommercialChild(process) { forced = true }.await(1_000, { true }, {}))
        assertFalse(forced); assertEquals(1, process.joined.get())
    }
    @Test fun aRealStalledOsChildIsDeadBeforeCancelledOwnershipReturns() = runBlocking {
        realChild(resist = false)
    }
    @Test fun aRealStalledOsChildIsForcedWhenGracefulStopDoesNotExit() = runBlocking {
        realChild(resist = true)
    }
    @Test fun repeatedEscalationCannotFollowAReusedPidOrReplacedPidFile() {
        var identity: RecordingCommercialPidLease.Identity? = RecordingCommercialPidLease.Identity(100, "500")
        val signals = ArrayList<Int>()
        val lease = RecordingCommercialPidLease({ identity }, { pid -> signals += pid })
        assertTrue(lease.force())
        identity = RecordingCommercialPidLease.Identity(100, "501")
        assertFalse(lease.force())
        identity = RecordingCommercialPidLease.Identity(101, "500")
        assertFalse(lease.force())
        assertEquals(listOf(100), signals)
    }
    @Test fun ownershipLossBetweenTheTwoProbesPreventsAnySignal() {
        var reads = 0
        val lease = RecordingCommercialPidLease({ if (++reads == 1) RecordingCommercialPidLease.Identity(100, "500") else null },
            { error("Unproved child must never receive a signal") })
        assertFalse(lease.force())
    }
    @Test fun anUnpublishedPidMayAppearButLaterReplacementsCannotAcquireTheLease() {
        var identity: RecordingCommercialPidLease.Identity? = null
        val signals = ArrayList<Int>()
        val lease = RecordingCommercialPidLease({ identity }, { pid -> signals += pid })
        assertFalse(lease.force())
        identity = RecordingCommercialPidLease.Identity(100, "500")
        assertTrue(lease.force())
        identity = null
        assertFalse(lease.force())
        identity = RecordingCommercialPidLease.Identity(101, "501")
        assertFalse(lease.force())
        assertEquals(listOf(100), signals)
    }
    @Test fun aRealChildWithDefaultDestroyForciblyStillNeedsOwnedSignalEscalation() = runBlocking {
        realChild(resist = true, androidDefaultForce = true)
    }
    @Test fun earlySetupFailureRetiresOnlyItsEmptyOwnedWorkspace() {
        val parent = temporary.newFolder("empty-setup")
        val work = File(parent, "owned").apply { assertTrue(mkdir()) }
        val unrelated = File(parent, "unrelated").apply { writeText("keep") }
        val workspace = RecordingCommercialWorkspace(parent, work, "token")
        assertFailsWith<java.io.IOException> {
            try { throw java.io.IOException("Owner setup failed") }
            finally { workspace.cleanup() }
        }
        assertFalse(work.exists()); assertEquals("keep", unrelated.readText())
    }
    @Test fun partialOwnerWriteFailureStillRetiresTheProvedWorkspace() {
        val parent = temporary.newFolder("partial-setup")
        val work = File(parent, "owned").apply { assertTrue(mkdir()) }
        val workspace = RecordingCommercialWorkspace(parent, work, "token")
        assertFailsWith<java.io.IOException> {
            try {
                workspace.initialize { owner -> owner.outputStream().use { it.write("tok".encodeToByteArray()); throw java.io.IOException("Write failed") } }
            } finally { workspace.cleanup() }
        }
        assertFalse(work.exists())
    }
    @Test fun setupCleanupNeverDeletesInjectedEntriesOrAReplacedDirectory() {
        val parent = temporary.newFolder("replaced-setup")
        val work = File(parent, "owned").apply { assertTrue(mkdir()) }
        val workspace = RecordingCommercialWorkspace(parent, work, "token")
        val unknown = File(work, "unknown").apply { writeText("keep") }
        workspace.cleanup()
        assertEquals("keep", unknown.readText())
        val retired = File(parent, "retired")
        assertTrue(work.renameTo(retired)); assertTrue(work.mkdir())
        val replacement = File(work, "replacement").apply { writeText("keep too") }
        workspace.cleanup()
        assertEquals("keep too", replacement.readText()); assertEquals("keep", File(retired, "unknown").readText())
    }
    private suspend fun realChild(resist: Boolean, androidDefaultForce: Boolean = false) = coroutineScope {
        val ready = File(temporary.newFolder(), "ready")
        val fixtureClass = CommercialBlockingChildFixture::class.java
        val classpath = listOf(fixtureClass.protectionDomain.codeSource.location, kotlin.Unit::class.java.protectionDomain.codeSource.location)
            .map { File(it.toURI()).absolutePath }.distinct().joinToString(File.pathSeparator)
        val java = File(System.getProperty("java.home"), "bin/java" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "")
        val process = ProcessBuilder(java.absolutePath, "-cp", classpath, fixtureClass.name, ready.absolutePath).start()
        val forced = AtomicBoolean(false)
        val gracefulRequested = AtomicBoolean(false)
        // Windows destroy() is already forceful, so use a controlled graceful-stop adapter
        // for this case while keeping the actual OS child and its real force/join operations.
        val observed = if (!resist) process else object : Process() {
            override fun getOutputStream() = process.outputStream
            override fun getInputStream() = process.inputStream
            override fun getErrorStream() = process.errorStream
            override fun exitValue() = process.exitValue()
            override fun waitFor() = process.waitFor()
            override fun destroy() { gracefulRequested.set(true) }
        }
        val signals = RecordingCommercialPidLease(read = {
            if (!process.isAlive) null else RecordingCommercialPidLease.Identity(hostPid(process), hostStart(process))
        }, signal = { pid -> assertEquals(hostPid(process), pid); forced.set(true); process.destroyForcibly() })
        val owner = RecordingCommercialChild(observed) {
            if (androidDefaultForce) signals.force() else { forced.set(true); process.destroyForcibly() }
            Unit
        }
        val task = launch(Dispatchers.IO) { owner.await(10_000, { true }, {}) }
        try {
            withTimeout(3_000) { while (!ready.isFile) { check(process.isAlive); delay(10) } }
            if (androidDefaultForce) {
                assertSame(observed, observed.destroyForcibly())
                assertTrue(process.isAlive, "Process's inherited default is only a graceful request")
            }
            task.cancel()
            withTimeout(3_000) { task.join() }
            assertFalse(process.isAlive)
            if (resist) { assertTrue(gracefulRequested.get()); assertTrue(forced.get()) }
        } finally {
            process.destroyForcibly()
            withContext(NonCancellable + Dispatchers.IO) { process.waitFor(3, TimeUnit.SECONDS); withTimeout(3_000) { task.cancelAndJoin() } }
        }
    }
    /** Public desktop APIs are absent from Android's compile SDK but present on the host JVM.
     * Reflect their public declaring types, not inaccessible ProcessImpl implementation classes. */
    private fun hostPid(process: Process): Int {
        val pid = (Process::class.java.getMethod("pid").invoke(process) as Number).toLong()
        require(pid in 2..Int.MAX_VALUE.toLong())
        return pid.toInt()
    }
    private fun hostStart(process: Process): String {
        val info = Process::class.java.getMethod("info").invoke(process)
        val api = Class.forName("java.lang.ProcessHandle\$Info")
        val start = (api.getMethod("startInstant").invoke(info) as java.util.Optional<*>).get() as java.time.Instant
        return start.toEpochMilli().toString()
    }
    private class Child : Process() {
        val destroyed = AtomicBoolean(false); val joined = AtomicInteger(); val entered = CountDownLatch(1)
        private val ended = AtomicBoolean(false); private var result = 0
        fun finish(code: Int) { result = code; ended.set(true) }
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun destroy() { destroyed.set(true) }
        override fun exitValue(): Int { entered.countDown(); if (!ended.get()) throw IllegalThreadStateException(); return result }
        override fun waitFor(): Int { check(ended.get()); joined.incrementAndGet(); return result }
    }
}

/** Only this JVM fixture is executed by host validation, never the production detector. */
object CommercialBlockingChildFixture {
    @JvmStatic fun main(args: Array<String>) {
        java.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), "ready")
        while (true) Thread.sleep(1_000)
    }
}
