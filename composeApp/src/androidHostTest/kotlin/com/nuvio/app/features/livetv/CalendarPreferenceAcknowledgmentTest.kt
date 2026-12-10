package com.nuvio.app.features.livetv

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.features.livetv.data.PrefValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CalendarPreferenceAcknowledgmentTest {
    private fun preferences(name: String): SharedPreferences {
        val context: Context = RuntimeEnvironment.getApplication()
        return context.getSharedPreferences("calendar-ack-$name", Context.MODE_PRIVATE).also {
            check(it.edit().clear().putString("old", "kept").putFloat("legacy-float", 1.25f).commit())
        }
    }

    private val candidate = mapOf(
        "text" to PrefValue.Str("saved"), "bool" to PrefValue.Bool(true),
        "int" to PrefValue.Int(2), "long" to PrefValue.Long(3),
        "set" to PrefValue.StringSet(setOf("a", "b")),
    )

    @Test fun acknowledgesOnlyTheExactTypedCommittedMap() {
        val preferences = preferences("typed")
        assertTrue(LiveTvPreferencesAndroid.writeAcknowledged(preferences, candidate, { true }))
        assertEquals(mapOf("text" to "saved", "bool" to true, "int" to 2, "long" to 3L,
            "set" to setOf("a", "b")), preferences.all)
    }

    @Test fun staleOwnerAndProtectionFailureLeaveTheOriginalMapUntouched() {
        val preferences = preferences("admission")
        val before = preferences.all.toMap()
        assertFalse(LiveTvPreferencesAndroid.writeAcknowledged(preferences, candidate, { false }))
        assertEquals(before, preferences.all)
        var protectionCalls = 0
        assertFailsWith<IllegalStateException> {
            LiveTvPreferencesAndroid.writeAcknowledged(preferences,
                candidate + ("usenet_sources_v1_p1" to PrefValue.Str("{}")), { true },
                protect = { _, _, _ -> protectionCalls++; error("synthetic key failure") })
        }
        assertEquals(1, protectionCalls)
        assertEquals(before, preferences.all)
    }

    @Test fun commitFalseAfterMemoryMutationRestoresEveryOriginalType() {
        val original = preferences("failed")
        val before = original.all.toMap()
        val wrapped = InterceptCommits(original) { call, editor ->
            if (call == 1) { editor.apply(); false } else editor.commit()
        }
        assertFalse(LiveTvPreferencesAndroid.writeAcknowledged(wrapped, candidate, { true }))
        assertEquals(before, original.all)
        assertEquals(2, wrapped.commits)
    }

    @Test fun successfulCommitWithWrongStoredValuesIsNotAcknowledged() {
        val original = preferences("mismatch")
        val before = original.all.toMap()
        val wrapped = InterceptCommits(original) { call, editor ->
            if (call == 1) { editor.putString("text", "wrong"); editor.commit() } else editor.commit()
        }
        assertFalse(LiveTvPreferencesAndroid.writeAcknowledged(wrapped, candidate, { true }))
        assertEquals(before, original.all)
    }

    @Test fun ownerRetiredDuringCommitRollsBackBeforeReturningFailure() {
        val original = preferences("retired")
        val before = original.all.toMap()
        var checks = 0
        assertFalse(LiveTvPreferencesAndroid.writeAcknowledged(original, candidate, { ++checks == 1 }))
        assertEquals(before, original.all)
        assertEquals(2, checks)
    }

    @Test fun failedRollbackIsSurfacedAsFailure() {
        val original = preferences("rollback")
        val wrapped = InterceptCommits(original) { _, editor -> editor.apply(); false }
        assertFailsWith<IllegalStateException> {
            LiveTvPreferencesAndroid.writeAcknowledged(wrapped, candidate, { true })
        }
        assertEquals(2, wrapped.commits)
    }

    private class InterceptCommits(
        private val delegate: SharedPreferences,
        private val commit: (Int, SharedPreferences.Editor) -> Boolean,
    ) : SharedPreferences by delegate {
        var commits = 0
            private set
        override fun edit(): SharedPreferences.Editor {
            val target = delegate.edit()
            return object : SharedPreferences.Editor by target {
                override fun clear(): SharedPreferences.Editor { target.clear(); return this }
                override fun commit(): Boolean = commit(++commits, target)
            }
        }
    }
}
