package com.nuvio.app.features.livetv.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.features.livetv.calendar.*
import com.nuvio.app.features.livetv.model.LiveTvClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp

/** Runs inside the existing Calendar entry sheet; never owns provider or metadata work. */
@Composable
internal fun CalendarPhonePlansContent(entry: CalendarEntry, ownerProfile: Int, hits: List<CalendarGuideHit>) {
    if (!CalendarPhonePlans.available || !CalendarPhonePlan.eligible(entry)) return
    val owner = CalendarPhonePlans.owner()?.takeIf { it.index == ownerProfile } ?: return
    val active by rememberUpdatedState(LocalScreenActive.current)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var mounted by remember(owner) { mutableStateOf(true) }
    DisposableEffect(owner) { onDispose { mounted = false } }
    fun current() = mounted && active && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && CalendarPhonePlans.owner() == owner
    val scope = rememberCoroutineScope()
    val state by CalendarPhonePlans.state.collectAsStateWithLifecycle()
    var busy by remember(owner) { mutableStateOf(false) }
    var failed by remember(owner) { mutableStateOf(false) }
    LaunchedEffect(owner) { withContext(Dispatchers.Default) { CalendarPhonePlans.ledger.show(owner, ::current) } }
    val plans = state.plans.takeIf { state.owner == owner }.orEmpty().filter {
        it.content == entry.contentId && (it.kind == CalendarPhonePlanKind.SERIES || it.season == entry.season && it.episode == entry.episode)
    }
    NuvioBottomSheetDivider()
    Text(stringResource(Res.string.livetv_calendar_phone_plans_title), style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    Text(stringResource(Res.string.livetv_calendar_phone_plans_description), style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    if (failed || state.owner == owner && state.problem) Text(stringResource(Res.string.livetv_calendar_phone_plans_failed),
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    val future = hits.any { it.ownerProfile == ownerProfile && it.guideStartMs != null && it.startMs > LiveTvClock.nowMs() }
    CalendarPhonePlanKind.entries.forEach { kind ->
        val plan = plans.firstOrNull { it.kind == kind }
        val title = stringResource(when (kind) {
            CalendarPhonePlanKind.RECORD -> Res.string.livetv_calendar_phone_plans_wait_record
            CalendarPhonePlanKind.REMIND -> Res.string.livetv_calendar_phone_plans_wait_remind
            CalendarPhonePlanKind.SERIES -> Res.string.livetv_calendar_phone_plans_series
        })
        if (plan == null && (!future || kind == CalendarPhonePlanKind.SERIES)) NuvioBottomSheetActionRow(
            title = title, icon = if (kind == CalendarPhonePlanKind.REMIND) Icons.Filled.Notifications else Icons.Filled.FiberManualRecord,
            onClick = {
                if (!busy && current()) scope.launch {
                    busy = true
                    try { failed = !CalendarPhonePlans.add(owner, entry, kind, ::current) } finally { busy = false }
                }
            })
        if (plan != null) {
            val status = stringResource(if (plan.cancelling) Res.string.livetv_calendar_phone_plans_cancelling
                else when (state.deferred[plan.id]) {
                    CalendarPlanRejection.PERMISSION -> Res.string.livetv_calendar_phone_plans_permission
                    CalendarPlanRejection.UNAVAILABLE -> Res.string.livetv_calendar_phone_plans_unavailable
                    CalendarPlanRejection.WRITE_FAILED -> Res.string.livetv_calendar_phone_plans_write_failed
                    CalendarPlanRejection.LIMIT -> Res.string.livetv_calendar_phone_plans_limit
                    CalendarPlanRejection.PAST -> Res.string.livetv_calendar_phone_plans_past
                    CalendarPlanRejection.STALE -> Res.string.livetv_calendar_phone_plans_stale
                    null -> if (plan.done.isNotEmpty()) Res.string.livetv_calendar_phone_plans_scheduled else Res.string.livetv_calendar_phone_plans_waiting
                })
            Text("$title · $status", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            NuvioBottomSheetActionRow(title = stringResource(Res.string.livetv_calendar_phone_plans_remove) + " · " + title,
                icon = Icons.Filled.Close, onClick = {
                    if (!busy && current()) scope.launch {
                        busy = true
                        try { failed = !CalendarPhonePlans.remove(owner, plan.id, ::current) } finally { busy = false }
                    }
                })
            if (kind == CalendarPhonePlanKind.REMIND && plan.done.isNotEmpty()) Text(stringResource(Res.string.livetv_calendar_phone_plans_reminder_note),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
    }
}
