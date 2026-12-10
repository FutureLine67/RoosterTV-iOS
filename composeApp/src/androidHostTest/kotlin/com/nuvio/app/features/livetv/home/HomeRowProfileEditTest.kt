package com.nuvio.app.features.livetv.home

import com.nuvio.app.features.livetv.data.LiveTvPreferencesStore
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Actual store guard, including a concurrent switch while an admitted edit holds the lock. */
class HomeRowProfileEditTest {
    private fun store() = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }

    @Test fun invalidOrOldProfileCannotRunTheTransformOrWriteAnEmptyKeyIntoAnotherProfile() {
        val preferences = store()
        preferences.onProfileChanged(2)
        val before = preferences.rawData.value
        var transformed = false
        assertFalse(preferences.editHomeRows(0) { transformed = true; "[]" })
        assertFalse(preferences.editHomeRows(-1) { transformed = true; "[]" })
        assertFalse(preferences.editHomeRows(1) { transformed = true; "[]" })
        assertFalse(transformed)
        assertEquals(before, preferences.rawData.value)
    }

    @Test fun concurrentProfileSwitchCannotRedirectAnAdmittedWriteToTheNewProfile() {
        val preferences = store()
        val original = HomeLiveRow("same-id", HomeLiveRow.KIND_SPORTS, "", title = "First")
        preferences.editHomeRows { HomeLiveRow.encode(listOf(original)) }
        preferences.onProfileChanged(2)
        preferences.editHomeRows { HomeLiveRow.encode(listOf(original.copy(title = "Second"))) }
        preferences.onProfileChanged(1)
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val switching = CountDownLatch(1)
        var accepted = false
        val edit = thread(name = "home-row-edit-test") {
            accepted = preferences.editHomeRows(1) {
                inside.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                HomeLiveRow.encode(listOf(original.copy(title = "First updated")))
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val switch = thread(name = "home-row-profile-test") {
            switching.countDown()
            preferences.onProfileChanged(2)
        }
        try { assertTrue(switching.await(5, TimeUnit.SECONDS)) } finally { release.countDown() }
        edit.join(5_000)
        switch.join(5_000)
        assertFalse(edit.isAlive)
        assertFalse(switch.isAlive)
        assertTrue(accepted)
        var raw: String? = null
        preferences.editHomeRows { raw = it; it.orEmpty() }
        assertEquals(listOf(original.copy(title = "Second")), HomeLiveRow.decode(raw))
        preferences.onProfileChanged(1)
        preferences.editHomeRows { raw = it; it.orEmpty() }
        assertEquals(listOf(original.copy(title = "First updated")), HomeLiveRow.decode(raw))
    }
}
