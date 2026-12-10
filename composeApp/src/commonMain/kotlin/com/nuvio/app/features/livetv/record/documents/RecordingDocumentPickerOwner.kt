package com.nuvio.app.features.livetv.record.documents

import kotlinx.atomicfu.atomic

/** An Activity Result is not authorization after the screen, account or selection changes. */
internal class RecordingDocumentPickerOwner(
    private val profile: Int,
    private val account: String,
    private val destination: String,
    private val generation: Long,
    private val currentProfile: () -> Int,
    private val currentAccount: () -> String,
    private val currentDestination: () -> String,
    private val currentGeneration: () -> Long,
    private val identitySnapshot: () -> Any,
) {
    internal class Ticket(val reconnectId: String?, val identity: Any)
    private val present = atomic(true)
    private val visible = atomic(true)
    private val pending = atomic<Ticket?>(null)
    fun visible(value: Boolean) { visible.value = value; if (!value) close() }
    private fun current(): Boolean = present.value && visible.value && profile > 0 &&
        currentProfile() == profile && currentAccount() == account && currentDestination() == destination && currentGeneration() == generation
    fun begin(reconnectId: String?): Ticket? {
        if (!current()) return null
        val ticket = Ticket(reconnectId, identitySnapshot())
        return ticket.takeIf { pending.compareAndSet(null, it) && current() && identitySnapshot() === ticket.identity }
            .also { if (it == null) pending.compareAndSet(ticket, null) }
    }
    fun current(ticket: Ticket): Boolean = pending.value === ticket && current() && identitySnapshot() === ticket.identity
    fun finish(ticket: Ticket) { pending.compareAndSet(ticket, null) }
    fun close() { present.value = false; pending.value = null }
}
