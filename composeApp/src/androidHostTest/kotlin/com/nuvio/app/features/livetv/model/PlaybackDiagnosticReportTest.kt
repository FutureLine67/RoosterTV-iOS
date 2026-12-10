package com.nuvio.app.features.livetv.model

import androidx.media3.common.Player
import com.nuvio.app.features.livetv.multiview.MultiviewPlaybackDiagnostics
import org.junit.Assert.*
import org.junit.Test

class PlaybackDiagnosticReportTest {
    @Test fun `short report keeps the verification gate and probe details`() {
        val verification = "VPN: vpn_verification_wait: gate=tunnel_probe; " +
            "auth=true; session_match=true; rx_seen=true; probe_verified=false; last_probe=failed; " +
            "probe_detail=https_error=timeout, dns_error=connection_failure; " +
            "probes=7; last_probe_ms=8000; last_probe_age_s=2; wait_s=60; ever_verified=false"
        val short = ReportShortener.shorten(
            header = "phone",
            lines = listOf("+10.0s  $verification") + (1..10).map { "+11.0s  Routine $it ${"x".repeat(70)}" },
            limit = 450,
        )
        assertTrue("gate=tunnel_probe" in short)
        assertTrue("wait_s=60; ever_verified=false" in short)
    }
    @Test fun `copied report preserves four readers and late transport fields beside real errors`() {
        var now = 0L
        val samples = mutableListOf<String>()
        val diagnostics = MultiviewPlaybackDiagnostics(samples::add, { now }, {
            "app_cpu_pct_of_one_core=25.00; cpu_window_ms=10000; cpu_scope=app_only_excludes_children"
        })
        val readers = List(4) { index -> diagnostics.register {
            MultiviewPlaybackDiagnostics.Snapshot(Player.STATE_READY, true, true, 8_000L - index * 1_000,
                null, null, null, if (index % 2 == 0) "HTTP_ONLY/http/protected" else "HTTP_ONLY/https/direct")
        } }
        now = 10_000; diagnostics.sample()
        val vpn = "VPN: vpn_traffic: received=300000000; sent=1000000; window_ms=10000; scope=HTTP_ONLY; " +
            "engine=OPENVPN3; phase=CONNECTED; uptime_s=300; tunnel_rates_valid=true; tunnel_rx_mbps=20.00; " +
            "tunnel_tx_mbps=0.10; coverage=media3_routed; media_sources=4; media_reading=4; media_bytes=25000000; " +
            "media_mbps=20.00; media_opens=4; media_open_fail=0; media_read_fail=0; media_eof=0; " +
            "media_timeouts=0; http_status=0; gate_max_ms=30; open_max_ms=40; read_block_max_ms=150; " +
            "consumer_gap_max_ms=20; last_byte_age_ms=10; app_cpu_pct_of_one_core=25.00; cpu_window_ms=10000; " +
            "cpu_scope=app_only_excludes_children"
        assertTrue(samples.single().length <= 700)
        assertTrue(vpn.length <= 700)
        val copied = ReportShortener.shorten("Build: TV fixture · Android 16", listOf(
            "+9.0s  $vpn", "+10.0s  ${samples.single()}", "+10.1s  Multiview: provider refused the stream (HTTP 401)",
        ), 1_900)
        assertTrue(copied.length <= 1_900)
        for (id in 1..4) assertTrue(copied.contains("R$id{"))
        for (field in listOf("tunnel_rx_mbps=20.00", "media_mbps=20.00", "gate_max_ms=30", "read_block_max_ms=150",
            "app_cpu_pct_of_one_core=25.00", "buf_ms=5000", "vpn_intent=HTTP_ONLY/https/direct", "HTTP 401")) {
            assertTrue("Lost diagnostic field $field", copied.contains(field))
        }
        readers.forEach { it.close() }
    }

    @Test fun `numeric normalization cannot combine different reader identities`() {
        val copied = ReportShortener.shorten("Build", listOf(
            "+1.0s  Multiview sample: R1{buf_ms=1000}",
            "+2.0s  Multiview sample: R2{buf_ms=2000}",
            "+3.0s  Multiview sample: R1{buf_ms=3000}",
        ), 1_900)
        assertTrue(copied.contains("R1{buf_ms=3000}"))
        assertTrue(copied.contains("R2{buf_ms=2000}"))
        assertFalse(copied.contains("buf_ms=1000"))
    }

}
