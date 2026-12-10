package com.nuvio.app.features.livetv.parental

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Parental controls: groups (and On Demand categories, under "vod:<uid>") that need the PIN.
 * Adult groups can be locked automatically by name. Once unlocked with the PIN, a group stays
 * open until the app is closed. The PIN and the locked groups live in Live TV's preferences
 * under the TV app's keys ("parental_pin", "lock_adult_content", "locked_groups").
 */
internal object ParentalControls {
    /** Bump when classification rules change: cached genre/adult derivations are replayed. */
    const val ADULT_RULE_VERSION = 1
    /** Unlocked by the PIN on Tidy View's Adult folder; also opens adult-named On Demand groups. */
    const val ADULT_ON_DEMAND = "vod:__adult"
    private val ADULT = Regex(
        """(?i)(\bxxx\b|\badults?\b|\bporn|\b18\s*\+|\+\s*18\b|\berotic|\bplayboy\b|\bhustler\b|\bbrazzers\b|\bredlight\b|\bsexy?\b|\bnsfw\b)"""
    )

    private val _unlocked = MutableStateFlow<Set<String>>(emptySet())
    /** Group ids unlocked with the PIN since the app started. */
    val unlocked: StateFlow<Set<String>> = _unlocked.asStateFlow()

    // These describe ordinary programmes/genres, rather than explicit adult content.
    private val NOT_ADULT = Regex(
        """(?i)\b(adults?\s*[-:|/]?\s*(animations?|animated|anime|cartoons?|toons?|swim|comed(y|ies)|dramas?|education|contemporary|fiction)""" +
            """|(animations?|animated|anime|cartoons?|toons?)\s*[-:|/(\[]*\s*(for\s+)?adults?|(young|new)\s+adults?)\b"""
    )
    fun isAdult(name: String): Boolean = ADULT.containsMatchIn(NOT_ADULT.replace(name, " "))

    private val ADULT_TITLE = Regex(
        """(?i)(\bxxx\b|\bporn|\[\s*18\s*\+\s*]|\(\s*18\s*\+\s*\)|\berotic|\bnsfw\b|\bbrazzers\b|\bhustler\b|\bplayboy\b)"""
    )
    /** A trusted regular-title identity suppresses a name hint, never an explicit adult genre. */
    fun isAdultTitle(name: String, genre: String?, known: Boolean = false): Boolean =
        (!known && ADULT_TITLE.containsMatchIn(name)) || (!genre.isNullOrBlank() && isAdult(genre))

    /** Adult channels (by their name or their group's name) never show in Recently watched or search. */
    fun isAdultChannel(ch: LiveChannel): Boolean = isAdult(ch.group) || isAdult(ch.name)

    fun enabled(s: LiveTvSettings = LiveTvPreferences.currentSettings()): Boolean = s.parentalPin.length >= 4

    /** Whether [id] (named [name]) needs the PIN right now. */
    fun isLocked(id: String, name: String, s: LiveTvSettings, lockedIds: Set<String>): Boolean {
        if (!enabled(s) || id in _unlocked.value) return false
        return id in lockedIds || (s.lockAdultContent && isAdult(name) && !(id.startsWith("vod:") && ADULT_ON_DEMAND in _unlocked.value))
    }

    /** Whether the channel's group needs the PIN right now (the current settings). */
    fun isLocked(ch: LiveChannel): Boolean =
        isLocked(ch.groupId, ch.group, LiveTvPreferences.currentSettings(), LiveTvPreferences.currentUserState().lockedGroups)

    /** Whether the group is locked by choice (not by the adult-name rule), for the settings list. */
    fun isLockedByChoice(id: String): Boolean = id in LiveTvPreferences.currentUserState().lockedGroups

    /** True (and the group stays open) if [pin] is right. */
    fun unlock(id: String, pin: String, s: LiveTvSettings = LiveTvPreferences.currentSettings()): Boolean {
        if (pin.trim() != s.parentalPin) return false
        _unlocked.value = _unlocked.value + id
        return true
    }

    /** Locks every unlocked group again (leaving the app, or the PIN changed). */
    fun relock() { _unlocked.value = emptySet(); _loginsUnlocked.value = false }

    // Playlist logins (server, username, password, playlist and guide links, backup files) behind
    // the PIN. Off unless the user turns it on ("lock_logins", the TV app's key); once the PIN is
    // entered they stay open until the app is closed, like locked groups.
    private val _loginsUnlocked = MutableStateFlow(false)

    /** Whether showing or handing out playlist logins needs the PIN right now. */
    fun loginsLocked(s: LiveTvSettings = LiveTvPreferences.currentSettings()): Boolean =
        enabled(s) && s.lockLogins && !_loginsUnlocked.value

    /** Whether passwords should show as dots (the lock is on, even once opened). */
    fun hideLogins(s: LiveTvSettings = LiveTvPreferences.currentSettings()): Boolean = enabled(s) && s.lockLogins

    /** True (and logins stay open) if [pin] is right. */
    fun unlockLogins(pin: String, s: LiveTvSettings = LiveTvPreferences.currentSettings()): Boolean {
        if (!checkPin(pin, s)) return false
        _loginsUnlocked.value = true
        return true
    }

    fun checkPin(pin: String, s: LiveTvSettings = LiveTvPreferences.currentSettings()): Boolean = pin.trim() == s.parentalPin

    /** Sets (or, with "", removes) the PIN. Everything unlocked locks again. */
    fun setPin(pin: String) {
        LiveTvPreferences.updateSettings { it.copy(parentalPin = pin.trim()) }
        relock()
    }
}
