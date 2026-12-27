package com.nuvio.app.connect

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectAdvancePolicyTest {
    private val lease = LeaseInfo("lease", expiresAtMs = 5000)
    private val current = ConnectCurrentState(
        sessionId = "session", itemId = "item", state = "ended", naturalEnded = true,
        advanceIntent = ConnectAdvanceIntent("intent", "item", "next", "lease", 4000),
    )

    @Test fun onlyFreshConnectedEnabledSessionCanConfirm() {
        assertTrue(canConfirmConnectAdvance(current, lease, true, true, 1000))
        assertFalse(canConfirmConnectAdvance(current, lease, false, true, 1000))
        assertFalse(canConfirmConnectAdvance(current, lease, true, false, 1000))
        assertFalse(canConfirmConnectAdvance(current.copy(autoplaySuspended = true), lease, true, true, 1000))
        assertFalse(canConfirmConnectAdvance(current.copy(naturalEnded = false), lease, true, true, 1000))
        assertFalse(canConfirmConnectAdvance(current.copy(state = "playing"), lease, true, true, 1000))
        assertFalse(canConfirmConnectAdvance(current, lease.copy(leaseId = "other"), true, true, 1000))
        assertFalse(canConfirmConnectAdvance(current, lease, true, true, 4000))
        assertFalse(canConfirmConnectAdvance(current.copy(itemId = "new"), lease, true, true, 1000))
        assertFalse(canConfirmConnectAdvance(current.copy(advanceIntent = null), lease, true, true, 1000))
    }
}
