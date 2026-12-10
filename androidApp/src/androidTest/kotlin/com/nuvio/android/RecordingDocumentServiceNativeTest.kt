package com.nuvio.android

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.MainActivity
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual foreground-service acknowledgment/cancellation, with no storage, account or provider. */
@RunWith(AndroidJUnit4::class)
class RecordingDocumentServiceNativeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val sessionType = Class.forName("com.nuvio.app.features.livetv.record.documents.RecordingDocumentReadSession")
    private val controller = Class.forName("com.nuvio.app.features.livetv.record.documents.RecordingDocumentPlaybackService")
    private val instance = controller.getField("INSTANCE").get(null)

    private inner class Session(val id: String = UUID.randomUUID().toString()) {
        val active = AtomicBoolean(true)
        val closes = AtomicInteger()
        val proxy: Any = Proxy.newProxyInstance(sessionType.classLoader, arrayOf(sessionType)) { proxyObject, method, arguments ->
            when (method.name) {
                "getSessionId" -> id
                "getTitle" -> "Owned service test recording"
                "isCurrent" -> active.get()
                "close" -> { if (active.getAndSet(false)) closes.incrementAndGet(); Unit }
                "toString" -> "Owned service test session"
                "hashCode" -> System.identityHashCode(proxyObject)
                "equals" -> arguments?.firstOrNull() === proxyObject
                else -> error("Unexpected read-session method")
            }
        }
    }

    private suspend fun start(session: Session): Boolean = suspendCoroutine { continuation ->
        try {
            val method = controller.getDeclaredMethod("start", Context::class.java, sessionType, Continuation::class.java)
            val returned = method.invoke(instance, context, session.proxy, continuation)
            if (returned !== COROUTINE_SUSPENDED) continuation.resume(returned as Boolean)
        } catch (error: InvocationTargetException) { continuation.resumeWithException(error.targetException) }
        catch (error: Throwable) { continuation.resumeWithException(error) }
    }

    private fun stop(session: Session) {
        controller.getDeclaredMethod("stop", Context::class.java, sessionType).invoke(instance, context, session.proxy)
    }

    @Suppress("DEPRECATION")
    private fun foreground(): Boolean = context.getSystemService(ActivityManager::class.java)
        .getRunningServices(100).any { it.service.className == "com.nuvio.app.features.livetv.record.documents.RecordingDocumentReadService" && it.foreground }

    @Test fun foregroundAcknowledgmentAndExactStopKeepTheOtherSessionAlive() {
        compose.waitForIdle()
        val first = Session(); val second = Session(); val replacement = Session(first.id)
        try {
            assertTrue(runBlocking { withTimeout(8000) { start(first) } })
            assertTrue(foreground())
            assertTrue(runBlocking { withTimeout(8000) { start(second) } })
            stop(first)
            compose.waitUntil(3000) { first.closes.get() == 1 }
            assertTrue(second.active.get()); assertEquals(0, second.closes.get())
            assertTrue(foreground())
            assertTrue(runBlocking { withTimeout(8000) { start(replacement) } })
            stop(first)
            assertTrue(replacement.active.get()); assertEquals(0, replacement.closes.get())
        } finally {
            stop(first); stop(second); stop(replacement)
            compose.waitUntil(5000) { first.closes.get() == 1 && second.closes.get() == 1 && replacement.closes.get() == 1 && !foreground() }
        }
    }

    @Test fun cancellationBeforeMainDispatchClosesTheAdmittedSessionWithoutResurrection() {
        compose.waitForIdle()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val input = Session()
        // Bound the intentionally delayed main dispatch to one second, including failures.
        Handler(Looper.getMainLooper()).post { entered.countDown(); release.await(1, TimeUnit.SECONDS) }
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            runBlocking {
                val job = launch(start = CoroutineStart.UNDISPATCHED) { start(input) }
                job.cancel(); release.countDown()
                withTimeout(4000) { job.join() }
            }
            InstrumentationRegistry.getInstrumentation().runOnMainSync { }
            assertFalse(input.active.get()); assertEquals(1, input.closes.get())
            compose.waitUntil(5000) { !foreground() }
        } finally { release.countDown(); stop(input) }
    }
}
