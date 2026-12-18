package com.nuvio.app.features.livetv.sports

/**
 * The input is already ordered by match priority. A Home row may need a score
 * now, but should not start a whole catalogue refresh just to display it.
 */
internal fun List<League>.backgroundScoreBatch(
    priorityIds: Set<String>,
    homeSources: Set<String>,
    startup: Boolean,
): List<League> {
    val (priority, others) = partition { it.id in priorityIds || "league:${it.id}" in homeSources }
    val (forRows, background) = others.partition { "" in homeSources || "sport:${it.sport.name}" in homeSources }
    val remaining = if (startup) forRows else forRows + background
    return priority + remaining.take(BackgroundLeagueBatchSize)
}

private const val BackgroundLeagueBatchSize = 8
