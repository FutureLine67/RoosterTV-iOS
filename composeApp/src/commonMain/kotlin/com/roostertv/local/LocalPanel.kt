package com.roostertv.local

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

private val accent = Color(0xFFFFAB54)
private val muted = Color(0xFFB9B7C3)
private val surface = Color(0xFF202127)
private val round = RoundedCornerShape(12.dp)

internal fun decodeMarket(body: String): Market {
    val root = Json.parseToJsonElement(body).jsonObject
    fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (root["saved"]?.jsonPrimitive?.booleanOrNull == false || "error" in root)
        throw LocalProblem("Your ZIP could not be saved. Check it and try again.")
    val stations = buildList {
        for (element in root["stations"]?.jsonArray.orEmpty()) {
            val s = element.jsonObject
            val callsign = s.text("callsign")
            if (callsign.isNotBlank()) {
                add(Station(callsign, s.text("channel"), s.text("network"), s.text("location"), s.text("distance")))
            }
        }
    }
    return Market(root.text("zip"), root.text("area"), stations.distinctBy { Triple(it.call, it.number, it.network) })
}

internal class LocalProblem(message: String) : Exception(message)

@Composable
internal fun Label(text: String, size: Int = 14, color: Color = Color.White, bold: Boolean = false) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal),
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Tile(label: String, modifier: Modifier = Modifier, tap: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.clip(round).background(if (focused) accent else Color(0xFF59311D))
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = tap)
        .padding(horizontal = 16.dp, vertical = 13.dp)) {
        Label(label, 14, if (focused) Color.Black else Color.White, true)
    }
}

@Composable
private fun Entry(text: String, hint: String, modifier: Modifier, zip: Boolean = false, edit: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(text, edit, modifier.clip(round).background(surface)
        .border(2.dp, if (focused) accent else Color.Transparent, round)
        .onFocusChanged { focused = it.isFocused }.padding(13.dp),
        textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
        singleLine = true, cursorBrush = SolidColor(accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (zip) KeyboardType.Number else KeyboardType.Text),
        decorationBox = { inner -> Box { if (text.isEmpty()) Label(hint, 14, muted); inner() } })
}

@Composable
internal fun <T> LocalPanel(
    profile: Int,
    feeds: List<Feed<T>>,
    request: suspend (String?) -> Market,
    play: (T) -> Unit,
    guideNow: (T, Long) -> String? = { _, _ -> null },
    modifier: Modifier = Modifier,
    tv: Boolean = false,
    back: (() -> Unit)? = null,
) = key(profile) {
    var market by remember { mutableStateOf<Market?>(null) }
    var zip by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var lookup by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var station by remember { mutableStateOf<Station?>(null) }
    var guideNowMs by remember { mutableLongStateOf(kotlin.time.Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(profile) {
        while (true) {
            delay(60_000)
            guideNowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        }
    }
    val focus = remember { FocusRequester() }
    val firstRow = remember { FocusRequester() }
    val currentRequest by rememberUpdatedState(request)
    LaunchedEffect(attempt) {
        busy = true
        error = null
        try {
            val result = currentRequest(lookup)
            market = result
            zip = result.zip
            editing = result.zip.isBlank()
            lookup = null
        } catch (e: CancellationException) { throw e }
        catch (e: LocalProblem) { error = e.message }
        catch (_: Exception) { error = "Couldn’t load local channels. Please try again." }
        finally { busy = false }
    }
    val list = market?.stations.orEmpty()
    val matches by produceState<Map<Station, List<Feed<T>>>>(emptyMap(), list, feeds) {
        value = emptyMap()
        value = withContext(Dispatchers.Default) { list.associateWith { rank(it, feeds) } }
    }
    val selected = station
    val ordered = remember(list, matches) { list.filter { !matches[it].isNullOrEmpty() } }
    val results = selected?.let { matches[it].orEmpty() }.orEmpty()
    Column(modifier.fillMaxSize().background(Color(0xFF101015)).statusBarsPadding()
        .padding(horizontal = if (tv) 36.dp else 16.dp, vertical = if (tv) 26.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selected != null || back != null) Tile("Back") { if (selected != null) station = null else back?.invoke() }
            Column(Modifier.weight(1f)) {
                Label(selected?.let { it.call + "  " + it.network } ?: "Local", 26, bold = true)
                Label(if (selected != null) "Choose a channel from your lineup" else
                    market?.area?.takeIf { it.isNotBlank() } ?: "Starred local channels for your US ZIP code", 14, muted)
            }
        }
        if (selected == null) {
            if (editing) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Entry(zip, "ZIP code", Modifier.weight(1f).focusRequester(focus), true) {
                        if (!busy) {
                            zip = it.filter { ch -> ch in '0'..'9' }.take(5)
                            error = null
                        }
                    }
                    Tile(if (busy) "Saving…" else "Save ZIP") {
                        if (!busy) {
                            if (zip.length != 5) error = "Enter a five-digit ZIP code."
                            else { lookup = zip; attempt++ }
                        }
                    }
                    if (!market?.zip.isNullOrEmpty()) Tile("Cancel") {
                        if (!busy) { zip = market?.zip.orEmpty(); lookup = null; editing = false; error = null }
                    }
                }
            } else if (!market?.zip.isNullOrEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Label("ZIP ${market?.zip}", 14, muted)
                    Tile("Edit ZIP") { editing = true }
                }
            } else if (busy) Label("Loading stations…", 14, muted)
            error?.let { Label(it, 14, accent); if (!editing) Tile("Retry") { if (!busy) { lookup = null; attempt++ } } }
            if (market != null && list.isNotEmpty()) {
                if (feeds.isNotEmpty() && matches.size != list.size) {
                    Label("Searching your channels…", 13, accent)
                } else Label("${ordered.size} matching local station${if (ordered.size == 1) "" else "s"}", 13, muted)
                if (feeds.isEmpty()) Label("Add a main Live TV source to find streams for these stations.", 14, accent)
                else if (ordered.isEmpty() && matches.size == list.size) Label("No available Live TV channels match these local stations.", 14, muted)
            } else if (!busy && !market?.zip.isNullOrEmpty()) Label("No starred channels for this ZIP. Star channels in the account dashboard.", 14, muted)
        } else {
            if (results.isEmpty()) Label("No matching Live TV channel for this station.", 14, muted)
        }
        if (tv) LaunchedEffect(selected, editing) {
            if (editing) runCatching { focus.requestFocus() }
        }
        if (tv && !editing && selected == null && list.isNotEmpty()) LaunchedEffect(market?.zip) {
            withFrameNanos { }
            runCatching { firstRow.requestFocus() }
        }
        key(selected, market?.zip) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 64.dp)) {
                if (selected == null) items(ordered) { item ->
                    val choices = matches[item].orEmpty()
                    val first = choices.firstOrNull()
                    StationRow(item.number, first?.logo, item.network + "  " + item.call,
                        listOfNotNull(first?.let { feed -> guideNow(feed.channel, guideNowMs) },
                            item.city.takeIf { it.isNotEmpty() }, item.distance.takeIf { it.isNotEmpty() }).joinToString(" • "),
                        if (first == null) "No matching stream" else if (choices.size == 1) "Play" else "${choices.size} feeds",
                        if (item == ordered.first()) Modifier.focusRequester(firstRow) else Modifier) {
                        if (choices.size == 1) play(choices.first().channel)
                        else if (choices.isNotEmpty()) station = item
                    }
                } else items(results) { feed ->
                    StationRow(selected.number, feed.logo, feed.name,
                        guideNow(feed.channel, guideNowMs) ?: selected.call, "Play") { play(feed.channel) }
                }
            }
        }
    }
}

@Composable
private fun StationRow(number: String, logo: String?, title: String, detail: String, action: String, modifier: Modifier = Modifier, tap: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().clip(round).background(if (focused) Color(0xFF392A24) else surface)
        .border(2.dp, if (focused) accent else Color.Transparent, round)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = tap).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(54.dp).clip(round).background(Color(0xFF15151B)), contentAlignment = Alignment.Center) {
            var failed by remember(logo) { mutableStateOf(false) }
            if (logo.isNullOrBlank() || failed) Label(number, 16, accent, true)
            else AsyncImage(model = logo, contentDescription = title, modifier = Modifier.fillMaxSize().padding(4.dp),
                onError = { failed = true })
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label(title, 16, bold = true)
            Label(detail, 12, muted)
        }
        Label(action, 14, accent, true)
    }
}
