package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.documents.RecordingDocumentPickerOwner
import kotlin.test.*

class RecordingDocumentPickerOwnerTest {
    private class State {
        var profile = 1
        var account = "account|profile"
        var destination = ""
        var generation = 0L
        var identity: Any = Any()
        fun owner() = RecordingDocumentPickerOwner(profile, account, destination, generation,
            { profile }, { account }, { destination }, { generation }, { identity })
    }

    @Test fun oneTicketOwnsTheResultAndStaleCompletionCannotRetireItsReplacement() {
        val state = State(); val owner = state.owner()
        val first = assertNotNull(owner.begin(null))
        assertNull(owner.begin(null))
        owner.finish(first)
        val next = assertNotNull(owner.begin("reconnect"))
        owner.finish(first)
        assertFalse(owner.current(first)); assertTrue(owner.current(next))
        assertEquals("reconnect", next.reconnectId)
    }

    @Test fun retiredOrRetainedInactiveScreenCannotReuseAQueuedResult() {
        val state = State(); val owner = state.owner()
        val ticket = assertNotNull(owner.begin(null))
        owner.visible(false); owner.visible(true)
        assertFalse(owner.current(ticket)); assertNull(owner.begin(null))
    }

    @Test fun profileSwitchInvalidatesTheCurrentResult() {
        val state = State(); val owner = state.owner()
        val ticket = assertNotNull(owner.begin(null))
        state.profile = 2
        assertFalse(owner.current(ticket))
    }

    @Test fun awayAndBackCannotReauthorizeATicketWhenDerivedStateConflates() {
        val state = State(); val owner = state.owner()
        val ticket = assertNotNull(owner.begin(null))
        state.profile = 2; state.generation++
        state.profile = 1; state.generation++
        assertFalse(owner.current(ticket))
    }

    @Test fun accountAndDestinationAreActualCapturedValues() {
        for (change in listOf<(State) -> Unit>({ it.account = "another|profile" }, { it.destination = "network" })) {
            val state = State(); val owner = state.owner()
            val ticket = assertNotNull(owner.begin(null))
            change(state)
            assertFalse(owner.current(ticket))
        }
    }

    @Test fun disposedOwnerAndInvalidProfileNeverLaunch() {
        val state = State(); val owner = state.owner()
        val ticket = assertNotNull(owner.begin(null))
        owner.close(); assertFalse(owner.current(ticket)); assertNull(owner.begin(null))
        state.profile = 0
        assertNull(state.owner().begin(null))
    }

    @Test fun sameIndexAccountAwayAndBackCannotReauthorizeAnOldTicket() {
        val state = State(); val owner = state.owner()
        val ticket = assertNotNull(owner.begin(null))
        state.account = "other|profile"; state.identity = Any()
        state.account = "account|profile"; state.identity = Any()
        assertFalse(owner.current(ticket))
        owner.finish(ticket)
        assertTrue(owner.current(assertNotNull(owner.begin(null))), "A fresh explicit choice can use the current account")
    }
}
