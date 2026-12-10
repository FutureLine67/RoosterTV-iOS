package com.nuvio.app.features.streams

import com.nuvio.app.features.livetv.model.LiveTvLoadReport
import com.nuvio.app.features.livetv.ondemand.OnDemandStreams

internal data class AddonLookupResult(
    val number: Int,
    val streamCount: Int,
    val failure: String?,
    val elapsedMs: Long,
)

/** Shareable diagnostics contain counts and fixed labels, with no titles, URLs, or account details. */
internal object StreamSourceLookupReport {
    private val httpStatus = Regex("\\bHTTP(?:/\\d(?:\\.\\d)?)?\\s+([1-5]\\d\\d)\\b", RegexOption.IGNORE_CASE)

    fun record(label: String, message: String) = LiveTvLoadReport.add("Source lookup ($label): $message")

    fun label(type: String, season: Int?, episode: Int?): String = when {
        season != null || episode != null -> "S${season ?: "?"}E${episode ?: "?"}"
        type.equals("series", true) || type.equals("tv", true) -> "series"
        type.equals("movie", true) -> "movie"
        else -> "item"
    }

    fun failureLabel(message: String?): String {
        val status = message?.let(httpStatus::find)?.groupValues?.get(1)
        return when {
            status != null -> "HTTP $status"
            message == null -> "request failed"
            message.contains("unknownhost", true) || message.contains("resolve host", true) -> "DNS failure"
            message.contains("timeout", true) || message.contains("timed out", true) -> "timeout"
            message.contains("certificate", true) || message.contains("SSL", true) || message.contains("TLS", true) -> "TLS failure"
            message.contains("cleartext", true) -> "cleartext blocked"
            message.contains("connect", true) || message.contains("unreachable", true) -> "connection failure"
            else -> "request failed"
        }
    }

    fun addons(attempted: Int, results: List<AddonLookupResult>): String = buildString {
        val found = results.count { it.streamCount > 0 }
        val empty = results.count { it.failure == null && it.streamCount == 0 }
        append("add-ons: $found returned streams, $empty empty")
        val failed = results.size - found - empty
        if (failed > 0) append(", $failed failed")
        val incomplete = attempted - results.size
        if (incomplete > 0) append(", $incomplete incomplete")
        if (results.isNotEmpty()) {
            append(". ")
            results.sortedWith(compareBy({ it.failure == null }, { it.streamCount != 0 }, { it.number }))
                .joinTo(this, "; ", limit = 6) {
                    val outcome = it.failure ?: if (it.streamCount == 0) "empty" else "${it.streamCount} streams"
                    "#${it.number} $outcome (${it.elapsedMs}ms)"
                }
        }
    }

    fun onDemandOnly(completions: List<StreamLoadCompletion>): String? {
        val (playlist, others) = completions.partition {
            it is StreamLoadCompletion.Addon && OnDemandStreams.isOnDemandGroup(it.group.addonId)
        }
        if (playlist.none { it.hasStreams() } || others.any { it.hasStreams() }) return null
        return when {
            others.isEmpty() -> "no other compatible sources were queried"
            others.any { it.hasError() } -> "other sources returned no streams and some requests failed"
            else -> "other sources returned no streams"
        }
    }

    private fun StreamLoadCompletion.hasStreams(): Boolean = when (this) {
        is StreamLoadCompletion.Addon -> group.streams.isNotEmpty()
        is StreamLoadCompletion.PluginScraper -> streams.isNotEmpty()
    }

    private fun StreamLoadCompletion.hasError(): Boolean = when (this) {
        is StreamLoadCompletion.Addon -> !group.error.isNullOrBlank()
        is StreamLoadCompletion.PluginScraper -> !error.isNullOrBlank()
    }
}
