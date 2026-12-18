package com.nuvio.app.features.livetv.model

/** Filters a list while reusing it when every item passes. */
internal inline fun <T> List<T>.filterOrSame(predicate: (T) -> Boolean): List<T> {
    var kept: ArrayList<T>? = null
    for (index in indices) {
        val item = this[index]
        if (predicate(item)) {
            kept?.add(item)
        } else if (kept == null) {
            kept = ArrayList()
            for (before in 0 until index) kept.add(this[before])
        }
    }
    return kept ?: this
}
