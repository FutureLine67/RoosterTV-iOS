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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.launch
import androidx.compose.ui.window.Dialog

private const val endpoint = "https://roostertv.nolanslab.cc/api/feedback"
private suspend fun submitReport(token: String, body: String) =
    com.nuvio.app.features.addons.httpRequestRaw(
        method = "POST", url = endpoint,
        headers = mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
        body = body, followRedirects = false,
    ).status

@Composable
internal fun FeedbackDialog(close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var bug by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    val accent = Color(0xFFFFAB54)
    val shape = RoundedCornerShape(14.dp)
    Dialog(onDismissRequest = { if (!busy) close() }) {
        Column(Modifier.widthIn(max = 520.dp).background(Color(0xFF17181E), shape)
            .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label("Suggestions & Bugs", 21, bold = true)
            if (!sent) {
                Label("Private GitHub issues are sent hourly. Leave out passwords, PINs and playlist links.", 13)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(if (bug) "✓ Bug" else "Bug") { if (!busy) bug = true }
                    Tile(if (!bug) "✓ Suggestion" else "Suggestion") { if (!busy) bug = false }
                }
                var focused by remember { mutableStateOf(false) }
                BasicTextField(message, { if (!busy && it.length <= 2000) { message = it; result = "" } },
                    Modifier.fillMaxWidth().heightIn(min = 104.dp, max = 174.dp)
                        .background(Color(0xFF242630), shape)
                        .border(2.dp, if (focused) accent else Color.Transparent, shape)
                        .onFocusChanged { focused = it.isFocused }.padding(12.dp),
                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                    cursorBrush = SolidColor(accent),
                    decorationBox = { field -> Box {
                        if (message.isEmpty()) Label(if (bug) "What happened? How can we reproduce it?" else "What would you like to change?", 14, Color.LightGray)
                        field()
                    } })
                Label("${message.length} / 2000", 12, Color.LightGray)
            }
            if (result.isNotBlank()) Label(result, 14, accent)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!sent) Tile(if (busy) "Sending…" else "Send") {
                    if (busy) return@Tile
                    if (message.trim().length < 8) {
                        result = "Write at least 8 characters."
                        return@Tile
                    }
                    busy = true
                    scope.launch {
                        try {
                            val token = SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken
                            val status = if (token.isNullOrBlank()) 401 else submitReport(token, buildJsonObject {
                                put("kind", if (bug) "Bug" else "Suggestion")
                                put("message", message.trim())
                                put("platform", "iOS")
                            }.toString())
                            result = when (status) {
                                202 -> { sent = true; message = ""; "Queued for the next hourly delivery. Thank you!" }
                                401, 403 -> "Sign in to RoosterTV to send feedback."
                                429 -> "Limit reached. Please try again in an hour."
                                400 -> "Remove links, credentials and personal details."
                                else -> "Could not send. Please try again."
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { result = "Connection failed. Please try again." }
                        finally { busy = false }
                    }
                }
                Tile(if (sent) "Done" else "Cancel") { if (!busy) close() }
            }
        }
    }
}
