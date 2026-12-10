package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.calendar.*
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.record.CalendarScheduleState
import com.nuvio.app.features.livetv.record.ChannelSnapshot
import com.nuvio.app.features.livetv.record.RecordingSchedule
import kotlinx.serialization.json.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CalendarPhonePlansTest {
    private val now = 1_800_000_000_000L
    private val owner = CalendarPhonePlanOwner.of("user-one", "profile-one", 1)!!
    private val other = CalendarPhonePlanOwner.of("user-two", "profile-two", 1)!!
    private fun entry(episode: Int = 1, at: Long = now + 3_600_000) = CalendarEntry(
        "ep|tt123|2|$episode", CalendarKind.EPISODE, "tt123", "series", "A show", null, null,
        season = 2, episode = episode, airMs = at, dayMs = at)
    private fun hit(profile: Int = 1, raw: Long? = now + 3_600_000) = CalendarGuideHit("channel", "Channel", null,
        EpgProgram(title = "A show", startMs = now + 3_600_000, stopMs = now + 7_200_000), guideStartMs = raw, ownerProfile = profile)

    private inner class Fixture {
        var disk: String? = null
        var permit = true
        var writeCount = 0
        var ensureCount = 0
        var cancelCount = 0
        var cancelPermit = true
        var result: CalendarPlanCommitResult = CalendarPlanCommitResult.Created("schedule")
        var failWriteAt = -1
        var hold: CompletableDeferred<Unit>? = null
        val started = CompletableDeferred<Unit>()
        var token = 0
        val ledger = CalendarPhonePlanLedger({ disk }, { disk != null }, { text, current ->
            writeCount++
            if (!permit || writeCount == failWriteAt || !current()) false else { disk = text; true }
        }, object : CalendarPhonePlanEffects {
            override suspend fun ensure(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan, entry: CalendarEntry,
                hit: CalendarGuideHit, current: () -> Boolean): CalendarPlanCommitResult {
                ensureCount++; started.complete(Unit); hold?.await()
                return if (current()) result else CalendarPlanCommitResult.Rejected(CalendarPlanRejection.STALE)
            }
            override suspend fun cancelRecordings(token: String, current: () -> Boolean): Boolean {
                cancelCount++; return cancelPermit && permit && current()
            }
        }, { "token-${++token}" })
        suspend fun add(kind: CalendarPhonePlanKind = CalendarPhonePlanKind.RECORD, e: CalendarEntry = entry()) =
            ledger.add(owner, e, kind, now) { true }
        suspend fun process(entries: List<CalendarEntry> = listOf(entry()), hits: Map<String, List<CalendarGuideHit>> = entries.associate { it.key to listOf(hit()) }, current: () -> Boolean = { true }) =
            ledger.process(owner, entries, hits, now, current)
    }

    @Test fun stableOwnerRequiresServerIdentityAndKeepsSameIndexAccountsSeparate() {
        assertNull(CalendarPhonePlanOwner.of("", "profile", 1))
        assertNull(CalendarPhonePlanOwner.of("user", "", 1))
        assertNull(CalendarPhonePlanOwner.of("user|other", "profile", 1))
        assertNull(CalendarPhonePlanOwner.of("user", "profile", 0))
        assertNotEquals(owner.key, other.key)
    }

    @Test fun automaticAdmissionRejectsUnrelatedSavedChannelAndKnownOtherSeasonsOrEpisodes() {
        val e = entry()
        val p = hit().program
        assertTrue(CalendarGuide.admitsPhonePlan(e, p)) // Missing EPG episode fields retain title/time matching.
        assertTrue(CalendarGuide.admitsPhonePlan(e, p.copy(episode = "S02E01")))
        assertFalse(CalendarGuide.admitsPhonePlan(e, p.copy(title = "Different programme")))
        assertFalse(CalendarGuide.admitsPhonePlan(e, p.copy(episode = "S01E01")))
        assertFalse(CalendarGuide.admitsPhonePlan(e, p.copy(episode = "S03E01")))
        assertFalse(CalendarGuide.admitsPhonePlan(e, p.copy(episode = "S02E02")))
        assertFalse(CalendarGuide.admitsPhonePlan(e.copy(streaming = true), p))
    }

    @Test fun failedIntentWritePublishesNoPlanAndNeverCallsScheduler() = runTest {
        val f = Fixture(); f.permit = false
        assertFalse(f.add()); f.process()
        assertNull(f.disk); assertTrue(f.ledger.state.value.plans.isEmpty()); assertEquals(0, f.ensureCount)
    }

    @Test fun schedulerFailureKeepsDurableIntentWithoutConsumption() = runTest {
        val f = Fixture(); assertTrue(f.add())
        f.result = CalendarPlanCommitResult.Rejected(CalendarPlanRejection.WRITE_FAILED)
        f.process()
        assertTrue(f.ledger.state.value.plans.single().done.isEmpty())
        assertTrue(CalendarPhonePlanCodec.decode(f.disk!!)!!.single().done.isEmpty())
        assertEquals(CalendarPlanRejection.WRITE_FAILED, f.ledger.state.value.deferred.values.single())
        f.result = CalendarPlanCommitResult.Created("scheduled")
        f.process(); f.process()
        assertEquals(listOf("2|1"), f.ledger.state.value.plans.single().done)
        assertEquals(2, f.ensureCount)
    }

    @Test fun ledgerAckFailureRetriesIdempotentSchedulerReceiptThenConsumesOnce() = runTest {
        val f = Fixture(); assertTrue(f.add()); f.failWriteAt = 2
        f.process()
        assertTrue(f.ledger.state.value.plans.single().done.isEmpty())
        f.result = CalendarPlanCommitResult.AlreadyPresent("scheduled")
        f.process(); f.process()
        assertEquals(2, f.ensureCount); assertEquals(listOf("2|1"), CalendarPhonePlanCodec.decode(f.disk!!)!!.single().done)
    }

    @Test fun realGuidePermissionFailureShowsDeferredReasonAndKeepsIntentForRetry() = runTest {
        val f = Fixture(); assertTrue(f.add(CalendarPhonePlanKind.REMIND))
        f.result = CalendarPlanCommitResult.Rejected(CalendarPlanRejection.PERMISSION)
        f.process()
        assertEquals(CalendarPlanRejection.PERMISSION, f.ledger.state.value.deferred.values.single())
        assertTrue(f.ledger.state.value.plans.single().done.isEmpty())
        f.result = CalendarPlanCommitResult.Created("reminder")
        f.process()
        assertTrue(f.ledger.state.value.deferred.isEmpty())
        assertEquals(listOf("2|1"), f.ledger.state.value.plans.single().done)
    }

    @Test fun staleProfileOrCancelledPassCannotConsumeItsPlan() = runTest {
        val f = Fixture(); assertTrue(f.add())
        f.hold = CompletableDeferred()
        var current = true
        val worker = async { f.process(current = { current }) }
        f.started.await(); current = false; f.hold!!.complete(Unit); worker.await()
        assertTrue(f.ledger.state.value.plans.single().done.isEmpty())
        assertTrue(CalendarPhonePlanCodec.decode(f.disk!!)!!.single().done.isEmpty())
    }

    @Test fun noGuideSyntheticPastWrongProfileStreamingOrBatchedEpisodeCannotCreateJobs() = runTest {
        val f = Fixture(); assertTrue(f.add())
        f.process(hits = emptyMap())
        f.process(hits = mapOf(entry().key to listOf(hit(raw = null))))
        f.process(hits = mapOf(entry().key to listOf(hit(profile = 2))))
        f.process(hits = mapOf(entry().key to listOf(hit().copy(program = EpgProgram(title = "A show", startMs = now - 1, stopMs = now + 1)))))
        f.process(entries = listOf(entry().copy(streaming = true)))
        f.process(entries = listOf(entry().copy(lastEpisode = 3)))
        assertEquals(0, f.ensureCount); assertTrue(f.ledger.state.value.plans.single().done.isEmpty())
    }

    @Test fun seriesUsesOnlyNewFutureEpisodesAndRecordsAnEpisodeOnceAcrossChannels() = runTest {
        val f = Fixture(); assertTrue(f.add(CalendarPhonePlanKind.SERIES))
        val watched = entry(2).copy(watched = true)
        val old = entry(3, now - 1)
        val fresh = entry(4)
        f.process(listOf(watched, old, fresh, fresh.copy(key = "other-calendar-key")))
        f.process(listOf(fresh))
        assertEquals(1, f.ensureCount); assertEquals(listOf("2|4"), f.ledger.state.value.plans.single().done)
    }

    @Test fun cancellationIsPersistedBeforeOwnedJobCancellationAndRetriedOnFailure() = runTest {
        val f = Fixture(); assertTrue(f.add(CalendarPhonePlanKind.SERIES))
        val id = f.ledger.state.value.plans.single().id
        f.failWriteAt = 2
        assertFalse(f.ledger.remove(owner, id) { true }); assertEquals(0, f.cancelCount)
        f.failWriteAt = -1; f.permit = false
        assertFalse(f.ledger.remove(owner, id) { true }); assertEquals(0, f.cancelCount)
        f.permit = true
        f.cancelPermit = false
        assertFalse(f.ledger.remove(owner, id) { true })
        assertTrue(CalendarPhonePlanCodec.decode(f.disk!!)!!.single().cancelling)
        f.cancelPermit = true
        f.process()
        assertEquals(2, f.cancelCount); assertTrue(f.ledger.state.value.plans.isEmpty())
    }

    @Test fun anotherAccountWithSameProfileIndexCannotReadRemoveOrExecutePlans() = runTest {
        val f = Fixture(); assertTrue(f.add())
        f.ledger.show(other) { true }
        assertTrue(f.ledger.state.value.plans.isEmpty())
        f.ledger.process(other, listOf(entry()), mapOf(entry().key to listOf(hit())), now) { true }
        assertTrue(f.ledger.remove(other, CalendarPhonePlan.id(entry(), CalendarPhonePlanKind.RECORD)) { true })
        assertEquals(0, f.ensureCount); assertEquals(1, CalendarPhonePlanCodec.decode(f.disk!!)!!.size)
    }

    @Test fun unknownVersionFieldsMalformedOrOversizedLedgerNeverGetsOverwritten() = runTest {
        for (raw in listOf("{\"version\":2,\"plans\":[]}", "{\"version\":1,\"plans\":[],\"future\":true}", "broken", "x".repeat(CalendarPhonePlanCodec.MAX_BYTES + 1))) {
            val f = Fixture(); f.disk = raw
            assertFalse(f.add()); assertEquals(raw, f.disk); assertEquals(0, f.ensureCount)
        }
    }

    @Test fun codecKeepsOtherOwnersAndBoundsDoneHistoryWithoutInterpretingTVPlans() {
        val p = CalendarPhonePlan("SERIES|tt123", owner.key, "token", CalendarPhonePlanKind.SERIES,
            "tt123", "A show", 2, 1, now, (1..120).map { "2|$it" })
        val decoded = CalendarPhonePlanCodec.decode(CalendarPhonePlanCodec.encode(listOf(p, p.copy(owner = other.key, token = "other-token"))))!!
        assertEquals(2, decoded.size); assertEquals(100, decoded.first().done.size); assertEquals("2|21", decoded.first().done.first())
        assertNull(CalendarPhonePlanCodec.decode("[{\"id\":\"series|tt123\",\"kind\":\"series\",\"content\":\"tt123\"}]"))
    }

    @Test fun acknowledgedSchedulerWritesRefusePartialMalformedOrOpaqueState() {
        val channel = ChannelSnapshot("ch", "source", "Channel", null, "https://example.invalid/live", emptyMap(), null)
        val schedule = RecordingSchedule("job", channel, "A show", null, null, now + 1_000_000, now + 2_000_000, false).toJson()
        fun state(value: JsonElement) = buildJsonObject { put("schedules", value) }
        assertTrue(CalendarScheduleState.readable(state(JsonArray(listOf(schedule)))))
        assertFalse(CalendarScheduleState.readable(state(JsonArray(listOf(schedule, JsonPrimitive(7))))))
        assertFalse(CalendarScheduleState.readable(state(JsonPrimitive("unreadable"))))
        assertFalse(CalendarScheduleState.readable(state(JsonArray(listOf(JsonObject(schedule + ("future" to JsonPrimitive(true))))))))
        assertFalse(CalendarScheduleState.readable(buildJsonObject { put("series", buildJsonArray { add(JsonPrimitive(7)) }) }))
        assertFalse(CalendarScheduleState.readable(buildJsonObject { put("phoneCalendarReceipts", buildJsonArray { add(JsonPrimitive(7)) }) }))
    }

    @Test fun schedulerGuardAcceptsOldMissingOptionalFieldsWithoutErasingTheirTypedFields() {
        val old = Json.parseToJsonElement("""{"schedules":[{"id":"old","channel":{"key":"ch"},"title":"Show","startMs":1800000001000,"stopMs":1800000002000,"useCatchup":false}]}""").jsonObject
        assertTrue(CalendarScheduleState.readable(old))
        assertFalse(CalendarScheduleState.readable(JsonObject(old + ("futureVersion" to JsonPrimitive(2)))))
        assertFalse(CalendarScheduleState.readable(JsonObject(old + ("repeats" to JsonPrimitive(false)))))
    }
}
