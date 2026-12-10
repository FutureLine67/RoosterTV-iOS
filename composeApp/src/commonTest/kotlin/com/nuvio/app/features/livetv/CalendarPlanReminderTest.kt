package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.calendar.*
import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.model.Reminder
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** Exercises ROOT's typed hook on the actual store, not an imitation reminder implementation. */
class CalendarPlanReminderTest {
    private fun reminder(channel: String = "ch") = Reminder(channel, "Channel", "A show", Long.MAX_VALUE - 1)

    @Test fun acknowledgedSaveOccursBeforePublicationAndFailureCannotConsumeIntent() {
        val store = LiveTvPreferencesStore()
        var permit = false
        var saves = 0
        var publishedBeforeSave = emptyList<Reminder>()
        store.installPersistence({ null }, {}, saveAcknowledged = { candidate, current ->
            saves++
            assertEquals(publishedBeforeSave, store.currentUserState().reminders)
            assertTrue(candidate.isNotEmpty())
            permit && current()
        })
        val before = store.rawData.value
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder()) { true })
        assertEquals(before, store.rawData.value)
        permit = true
        val created = assertIs<CalendarPlanCommitResult.Created>(store.ensureCalendarReminder(1, reminder()) { true })
        assertEquals("ch|${Long.MAX_VALUE - 1}", created.id)
        assertEquals(listOf(reminder()), store.currentUserState().reminders)
        publishedBeforeSave = listOf(reminder())
        assertIs<CalendarPlanCommitResult.AlreadyPresent>(store.ensureCalendarReminder(1, reminder()) { true })
        assertEquals(3, saves)
        permit = false
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder()) { true })
        assertEquals(publishedBeforeSave, store.currentUserState().reminders)
    }

    @Test fun staleProfileCurrentGuardOrUnavailablePersistenceNeverPublishesReminder() {
        val store = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder()) { true })
        var saves = 0
        store.installPersistence({ null }, {}, saveAcknowledged = { _, current -> saves++; current() })
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(2, reminder()) { true })
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder()) { false })
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder().copy(startMs = 1)) { true })
        assertEquals(0, saves); assertTrue(store.currentUserState().reminders.isEmpty())
    }

    @Test fun thrownWriteRetainsExactMapAndProfileDestinationIsCapturedExplicitly() {
        val store = LiveTvPreferencesStore()
        store.installPersistence({ null }, {}, saveAcknowledged = { _, _ -> error("disk full") })
        val before = store.rawData.value
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder()) { true })
        assertEquals(before, store.rawData.value)
        store.installPersistence({ before }, {}, saveAcknowledged = { _, current -> current() })
        store.onProfileChanged(2)
        assertIs<CalendarPlanCommitResult.Created>(store.ensureCalendarReminder(2, reminder("profile-two")) { true })
        store.onProfileChanged(1)
        assertTrue(store.currentUserState().reminders.isEmpty())
        store.onProfileChanged(2)
        assertEquals("profile-two", store.currentUserState().reminders.single().channelKey)
    }

    @Test fun malformedReminderListCannotBeOverwrittenByAPlan() {
        val store = LiveTvPreferencesStore()
        var acknowledged = 0
        store.installPersistence({ mapOf(LiveTvKeys.reminders to PrefValue.Str("[{\"k\":\"old\",\"s\":\"unknown\"}]")) }, {},
            saveAcknowledged = { _, _ -> acknowledged++; true })
        val before = store.rawData.value
        assertIs<CalendarPlanCommitResult.Rejected>(store.ensureCalendarReminder(1, reminder()) { true })
        assertEquals(before, store.rawData.value)
        assertEquals(0, acknowledged)
    }

    @Test fun addingAPlanPreservesUnknownFieldsInExistingReminders() {
        val old = "[{\"k\":\"old\",\"c\":\"Channel\",\"t\":\"Old\",\"s\":1000,\"future\":{\"keep\":true}}]"
        val store = LiveTvPreferencesStore()
        store.installPersistence({ mapOf(LiveTvKeys.reminders to PrefValue.Str(old)) }, {},
            saveAcknowledged = { _, current -> current() })
        assertIs<CalendarPlanCommitResult.Created>(store.ensureCalendarReminder(1, reminder()) { true })
        val saved = (store.rawData.value[LiveTvKeys.reminders] as PrefValue.Str).value
        assertTrue(saved.contains("\"future\":{\"keep\":true}"))
        assertEquals(2, store.currentUserState().reminders.size)
    }

    @Test fun importedTVPlansAndMovieBellsRemainOpaqueChoicesAndCannotPopulatePhoneLedger() = runTest {
        val tvPlans = "[{\"id\":\"series|tt123\",\"kind\":\"series\",\"content\":\"tt123\",\"future\":true}]"
        val bells = "[{\"id\":\"air|ch|123\",\"type\":\"airing\",\"name\":\"Movie\",\"future\":true}]"
        val store = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
        store.importFromSync(buildJsonObject {
            put(LiveTvKeys.calendarPlans, buildJsonObject { put("t", "str"); put("v", tvPlans) })
            put(LiveTvKeys.calendarFollows, buildJsonObject { put("t", "str"); put("v", bells) })
        })
        assertEquals(PrefValue.Str(tvPlans), store.rawData.value[LiveTvKeys.calendarPlans])
        assertTrue(store.currentUserState().reminders.isEmpty())
        var writes = 0
        var effects = 0
        val ledger = CalendarPhonePlanLedger({ null }, { false }, { _, _ -> writes++; true }, object : CalendarPhonePlanEffects {
            override suspend fun ensure(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan, entry: CalendarEntry, hit: CalendarGuideHit, current: () -> Boolean): CalendarPlanCommitResult {
                effects++; return CalendarPlanCommitResult.Created("unexpected")
            }
            override suspend fun cancelRecordings(token: String, current: () -> Boolean) = true
        }, { "token" })
        ledger.show(CalendarPhonePlanOwner.of("user", "profile", 1)!!) { true }
        assertTrue(ledger.state.value.plans.isEmpty()); assertEquals(0, writes); assertEquals(0, effects)
        assertTrue(store.exportForBackup().toString().contains("future"))
    }
}
