package com.nuvio.app.features.sharing
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.userId
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDefaultsDidChangeNotification

/**
 * iOS keeps every setting in the standard user defaults, under the same names the Android app uses in
 * its preference files ("<key>_<profile>" for per-profile settings, "<key>" for the others), so the
 * Android adapter's job maps onto one store here.
 *
 * Android routes a setting that is shared by all profiles to "<key>_all" whenever any screen reads it.
 * The iOS settings screens read "<key>_<profile>" directly, so here every profile that shares a setting
 * keeps a copy of "<key>_all": a change made on one profile's settings screen is copied to "<key>_all"
 * and to the other sharing profiles, and a change to "<key>_all" (sync, restore, Copy Settings) is
 * copied to every sharing profile.
 */
@OptIn(ExperimentalForeignApi::class, FlowPreview::class)
internal actual object SharingPlatform {
    private val defaults: NSUserDefaults get() = NSUserDefaults.standardUserDefaults
    private const val POLICY = "settings_sharing_policy_"

    /** Settings the iOS app doesn't have (or keeps elsewhere); left out of the page, sync and backups here. */
    private val missingOwners = setOf(
        "native:livetv_dns",
        "native:nuvio_updater",
        "native:seek_thumbnails",
        "native:app_icon_settings",
    )
    private val missingKeys = setOf(
        "native:nuvio_player_settings/libass_render_mode",
        "native:nuvio_player_settings/libass_render_scale",
        "native:nuvio_player_settings/adaptive_vod_buffer_enabled",
        "native:nuvio_player_settings/subtitle_ass_style",
        "native:nuvio_player_settings/night_mode",
        "native:nuvio_player_settings/still_watching_enabled",
        "native:nuvio_player_settings/still_watching_episode_threshold",
    )
    /** Where iOS stores a setting under a different name than Android. */
    private val renamed = mapOf("native:nuvio_sentry_settings/enabled" to "sentry_enabled")

    actual fun supports(field: SharingField): Boolean =
        field.owner !in missingOwners && "${field.owner}/${field.key}" !in missingKeys

    private var started = false
    actual val available: Boolean get() = started
    private val revision = MutableStateFlow(0L)
    actual val changes: StateFlow<Long> = revision
    private val poke = MutableStateFlow(0L)
    private val lock = SynchronizedObject()

    /** Last value of each "<key>_<profile>" copy that this file wrote or already copied, to tell a user change from a copy. */
    private val mirrored = HashMap<String, JsonElement?>()
    private var lastSnapshot: Map<String, JsonElement?> = emptyMap()

    fun initialize() {
        if (started) return
        started = true
        SharingPolicy.install(defaults.stringForKey(POLICY)) { defaults.setObject(it, forKey = POLICY); true }
        SharingPolicy.bindAccount(
            { AuthRepository.state.value.userId.orEmpty() },
            { account -> defaults.stringForKey(POLICY + "_" + account) },
            { account, value -> defaults.setObject(value, forKey = POLICY + "_" + account); true },
        )
        SharingTransfer.profileSlot = { uuid -> ProfileRepository.state.value.profiles.firstOrNull { it.id == uuid }?.profileIndex }
        SharingPolicy.legacyChoice = { field ->
            SharingTransfer.legacyWire(field)?.let { com.nuvio.app.features.livetv.sync.SyncParts.explicitChoice(it) }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch { AuthRepository.state.collect { SharingPolicy.ensureAccount() } }
        scope.launch {
            var lastAttempt: Pair<Int, Int>? = null
            combine(
                ProfileRepository.state.map { it.profiles.map { p -> p.profileIndex to p.id } }.distinctUntilChanged(),
                SharingTransactions.changes,
            ) { roster, epoch -> roster to epoch }.collect { (roster, epoch) ->
                if (epoch % 2L != 0L) return@collect
                val pending = LiveTvPreferences.rawData.value.filterKeys { it.startsWith(SharingTransfer.PREFIX + "mobile_") }
                val attempt = pending.hashCode() to roster.hashCode()
                if (pending.isEmpty() || attempt == lastAttempt) return@collect
                val token = runCatching { SharingTransactions.begin() }.getOrNull() ?: return@collect
                lastAttempt = attempt
                try {
                    restore(com.nuvio.app.features.livetv.data.LiveTvBackup.exportForSync(pending))
                } catch (e: Exception) {
                    com.nuvio.app.features.livetv.model.LiveTvLoadReport.add("Settings sharing: deferred restore could not be completed; retry setup sync.")
                } finally {
                    SharingTransactions.finish(token)
                }
            }
        }
        // Keep shared copies in step, and tell the page when a setting changes anywhere in the app.
        NSNotificationCenter.defaultCenter.addObserverForName(NSUserDefaultsDidChangeNotification, null, null) { _ ->
            poke.update { it + 1 }
        }
        scope.launch { SharingPolicy.state.collect { poke.update { it + 1 } } }
        scope.launch { ProfileRepository.state.map { s -> s.profiles.map { it.profileIndex } }.distinctUntilChanged().collect { poke.update { it + 1 } } }
        scope.launch { poke.debounce(150).collect { runCatching { settle() } } }
    }

    fun forgetProfile(profile: Int) {
        if (!started) return
        for (field in SharingCatalog.fields.filter { it.owner.startsWith("native:") && it.profiled && !it.ownerManaged }) {
            defaults.removeObjectForKey(storeKey(field, profile))
        }
        if (SharingPolicy.initialized) {
            val rules = SharingPolicy.current
            val next = rules.withoutProfile(profile)
            if (next.encode() != rules.encode()) SharingPolicy.saveNow(next, rules.revision)
        }
    }

    private fun name(field: SharingField) = renamed["${field.owner}/${field.key}"] ?: field.key
    private fun storeKey(field: SharingField, profile: Int, shared: Boolean = false) =
        if (field.profiled) "${name(field)}_${if (shared) "all" else profile.toString()}" else name(field)

    private fun profiles(): List<Int> = ProfileRepository.state.value.profiles.map { it.profileIndex }.ifEmpty { listOf(1) }

    actual fun read(profile: Int, fields: List<SharingField>): Map<String, JsonElement> = buildMap {
        for ((slot, group) in fields.filter { supports(it) }.groupBy { it.owner to (it.profiled && SharingPolicy.current.scope(it, profile) == SharingScope.ALL_PROFILES) }) {
            for ((key, leaves) in group.groupBy { storeKey(it, profile, slot.second) }) {
                putAll(SharingSnapshot.readMany(load(key), leaves))
            }
        }
    }

    actual fun write(profile: Int, fields: List<SharingField>, values: Map<String, JsonElement>, guard: () -> Unit, shared: Boolean) {
        val usable = fields.filter { supports(it) }
        if (usable.isEmpty()) return
        require(usable.all { it.owner.startsWith("native:") && !it.ownerManaged && SharingCatalog.byId[it.id] == it })
        var changed = false
        var language: String? = null
        synchronized(lock) {
            for ((key, leaves) in usable.groupBy { storeKey(it, profile, shared) }) {
                guard()
                val old = load(key)
                val value = SharingSnapshot.patch(old, leaves, values)
                if (old != value) {
                    store(key, value)
                    changed = true
                    if (leaves.any { it.key == "selected_app_language" }) language = value?.jsonObject?.get("v")?.jsonPrimitive?.content
                }
                // A copy written for this profile on purpose is not a change made on its settings screen.
                if (!shared && usable.any { it.profiled }) mirrored[key] = load(key)
            }
            if (shared) mirrorShared()
        }
        if (!changed) return
        language?.let { runCatching { com.nuvio.app.features.settings.ThemeSettingsStorage.saveSelectedAppLanguage(it) } }
        if (shared || profile == ProfileRepository.activeProfileId || usable.any { !it.profiled }) SharingController.reloadActive()
        revision.update { it + 1 }
        LiveTvPreferences.platformSettingsChanged()
    }

    actual fun export(backup: Boolean): JsonObject = buildJsonObject {
        if (!available) return@buildJsonObject
        for (profile in profiles()) {
            val fields = SharingCatalog.fields.filter {
                (it.profiled || profile == 1) &&
                    (if (backup) !it.ownerManaged && (it.owner != "live" || it.profiled) else it.canBridge) &&
                    (backup || SharingPolicy.current.canSync(it, profile)) &&
                    (backup || SharingPolicy.current.isManaged(it, profile) || (it.owner.startsWith("native:") && it.coreFeature in setOf("home_catalog_settings", "library_display_settings", "torrent_settings", "discover_selection", "sentry", "profile_preferences")))
            }
            val values = read(profile, fields.filter { it.owner != "live" }) + LiveTvPreferences.sharingRead(profile, fields.filter { it.owner == "live" })
            for (field in fields) put(
                SharingTransfer.wire(field, profile),
                SharingTransfer.entry(
                    field, profile, values[field.id],
                    if (field.profiled && SharingPolicy.current.scope(field, profile) != SharingScope.ALL_PROFILES) ProfileRepository.state.value.profiles.firstOrNull { it.profileIndex == profile }?.id else null,
                ),
            )
        }
    }

    actual fun restore(data: JsonObject, backup: Boolean) {
        val entries = data.mapNotNull { (k, v) -> SharingTransfer.incoming(k, v, backup) }
        val profiles = profiles().toSet()
        val existing = entries.filter { e ->
            e.profile in profiles && (!e.field.profiled || e.shared || e.identity != null && ProfileRepository.state.value.profiles.any { it.profileIndex == e.profile && it.id == e.identity })
        }
        if (existing.isEmpty()) return
        var rules = SharingPolicy.current
        val prior = rules
        val pinned = if (backup) emptyList() else existing.filter { it.field.profiled && it.scope == SharingScope.ALL_PROFILES }
            .flatMap { e -> prior.privateSyncOverrides(e.field, profiles).map { e.field to it } }.distinct()
        for ((field, profile) in pinned) {
            val values = if (field.owner == "live") LiveTvPreferences.sharingRead(profile, listOf(field)) else read(profile, listOf(field))
            if (field.owner == "live") LiveTvPreferences.sharingWrite(profile, listOf(field), values) else write(profile, listOf(field), values)
            rules = rules.withScope(field, profile, SharingScope.THIS_PROFILE).manage(field, profile)
        }
        for (e in existing) if (e.field.profiled) rules = if (e.shared) rules.copy(allProfiles = rules.allProfiles + e.field.id, revision = rules.revision + 1)
        else if (e.scope == SharingScope.ALL_PROFILES) rules.join(e.field, e.profile)
        else rules.withScope(e.field, e.profile, SharingScope.THIS_PROFILE).manage(e.field, e.profile)
        var refresh = false
        for ((slot, group) in existing.groupBy { it.profile to (it.scope == SharingScope.ALL_PROFILES) }) {
            if (slot.first == ProfileRepository.activeProfileId || slot.second) refresh = true
            val values = group.mapNotNull { e -> e.value?.let { e.field.id to it } }.toMap()
            val live = group.filter { it.field.owner == "live" }.map { it.field }
            val native = group.filter { it.field.owner != "live" }.map { it.field }
            LiveTvPreferences.sharingWrite(slot.first, live, values, shared = slot.second)
            write(slot.first, native, values, shared = slot.second)
        }
        if (rules.encode() != SharingPolicy.current.encode()) SharingPolicy.saveNow(rules)
        LiveTvPreferences.edit { p ->
            for (e in existing) {
                val wire = SharingTransfer.wire(e.field, e.profile, e.scope)
                val expected = data[wire]?.jsonObject?.get("v")?.jsonPrimitive?.content
                if ((p[wire] as? com.nuvio.app.features.livetv.data.PrefValue.Str)?.value == expected) p.remove(wire)
            }
        }
        synchronized(lock) { mirrorShared() }
        if (refresh) SharingController.reloadActive()
    }

    /** After any change: copy shared settings between profiles, and tell the page if a setting changed. */
    private fun settle() {
        if (!SharingPolicy.initialized) return
        val copied = synchronized(lock) { mirrorShared() }
        if (copied) SharingController.reloadActive()
        val snapshot = HashMap<String, JsonElement?>()
        val ids = profiles()
        for (field in SharingCatalog.fields) {
            if (!field.owner.startsWith("native:") || !supports(field)) continue
            if (field.profiled) {
                for (p in ids) storeKey(field, p).let { snapshot[it] = load(it) }
                storeKey(field, 0, true).let { snapshot[it] = load(it) }
            } else storeKey(field, 0).let { snapshot[it] = load(it) }
        }
        val first = lastSnapshot.isEmpty()
        if (snapshot != lastSnapshot) {
            lastSnapshot = snapshot
            if (!first) {
                revision.update { it + 1 }
                LiveTvPreferences.platformSettingsChanged()
            }
        }
    }

    /** Returns true when it changed any profile's copy. Call with [lock] held. */
    private fun mirrorShared(): Boolean {
        if (!SharingPolicy.initialized) return false
        val rules = SharingPolicy.current
        val ids = profiles()
        var copied = false
        val sharedFields = SharingCatalog.fields.filter { it.owner.startsWith("native:") && it.canCopy && supports(it) }
        for ((key, fields) in sharedFields.groupBy { name(it) }) {
            val allKey = "${key}_all"
            // Each profile's copy as it was before this pass, to see which settings someone changed.
            val before = ids.associateWith { load("${key}_$it") }
            for (field in fields) {
                val sharing = ids.filter { p -> rules.isExplicit(field, p) && rules.scope(field, p) == SharingScope.ALL_PROFILES }
                if (sharing.isEmpty()) continue
                // A change made on one sharing profile's own settings screen becomes the shared value.
                val edited = sharing.firstOrNull { p ->
                    val ownKey = "${key}_$p"
                    ownKey in mirrored && SharingSnapshot.read(mirrored[ownKey], field) != SharingSnapshot.read(before[p], field)
                }
                if (edited != null) {
                    val mine = SharingSnapshot.read(before[edited], field)
                    val common = load(allKey)
                    if (SharingSnapshot.read(common, field) != mine) {
                        store(allKey, SharingSnapshot.patch(common, listOf(field), mine?.let { mapOf(field.id to it) } ?: emptyMap()))
                    }
                }
                val value = SharingSnapshot.read(load(allKey), field)
                for (p in sharing) {
                    val ownKey = "${key}_$p"
                    val own = load(ownKey)
                    if (SharingSnapshot.read(own, field) != value) {
                        store(ownKey, SharingSnapshot.patch(own, listOf(field), value?.let { mapOf(field.id to it) } ?: emptyMap()))
                        copied = true
                    }
                }
            }
            for (p in ids) "${key}_$p".let { mirrored[it] = load(it) }
        }
        return copied
    }

    /** Reads a stored setting as a typed entry ({"t":…,"v":…}), the form the Android adapter uses. */
    private fun load(key: String): JsonElement? {
        val raw = defaults.objectForKey(key) ?: return null
        return when (raw) {
            is String -> SharingValue.encode(raw)
            is Boolean -> SharingValue.encode(raw)
            is Int -> SharingValue.encode(raw)
            is Long -> SharingValue.encode(raw)
            is Float -> SharingValue.encode(raw)
            is Double -> SharingValue.encode(raw.toFloat())
            is NSNumber -> number(raw)
            is List<*> -> SharingValue.encode(raw.filterIsInstance<String>().toSet())
            is Set<*> -> SharingValue.encode(raw.filterIsInstance<String>().toSet())
            else -> defaults.stringArrayForKey(key)?.let { list -> SharingValue.encode(list.filterIsInstance<String>().toSet()) }
                ?: defaults.stringForKey(key)?.let { SharingValue.encode(it) }
        }
    }

    private fun number(value: NSNumber): JsonElement = when (value.objCType?.toKString()) {
        "c", "B" -> SharingValue.encode(value.boolValue)
        "f", "d" -> SharingValue.encode(value.floatValue)
        else -> value.longLongValue.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) SharingValue.encode(it.toInt()) else SharingValue.encode(it) }
    }

    private fun store(key: String, value: JsonElement?) {
        if (value == null) {
            defaults.removeObjectForKey(key)
            return
        }
        require(SharingSnapshot.valid(value))
        val obj = value.jsonObject
        val v = obj.getValue("v")
        when (obj.getValue("t").jsonPrimitive.content) {
            "b" -> defaults.setBool(v.jsonPrimitive.boolean, forKey = key)
            "i", "l" -> defaults.setInteger(v.jsonPrimitive.long, forKey = key)
            "f" -> defaults.setFloat(v.jsonPrimitive.float, forKey = key)
            "d" -> defaults.setDouble(v.jsonPrimitive.content.toDouble(), forKey = key)
            "str" -> defaults.setObject(v.jsonPrimitive.content, forKey = key)
            "s" -> defaults.setObject(v.jsonArray.map { it.jsonPrimitive.content }.sorted(), forKey = key)
            else -> error("Unsupported setting")
        }
    }

}
