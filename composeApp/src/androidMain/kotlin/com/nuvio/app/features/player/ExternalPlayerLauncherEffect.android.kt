package com.nuvio.app.features.player

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
actual fun rememberExternalPlayerLauncher(
    onResult: (ExternalPlaybackResult?) -> Unit,
): (ExternalPlayerIntentResult.Success) -> Boolean {
    // Activity results contain no launch identity. This also survives process recreation,
    // when a previous ordinary player's result must not retire a newer recording reader.
    var awaitingResult by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        contract = ExternalPlayerActivityContract(),
    ) { playerResult ->
        awaitingResult = false
        val commonResult = playerResult?.let {
            ExternalPlaybackResult(
                positionMs = it.positionMs,
                durationMs = it.durationMs,
                endedByUser = it.endedByUser,
            )
        }
        onResult(commonResult)
    }

    return remember(launcher) {
        { intentResult: ExternalPlayerIntentResult.Success ->
            val intent = intentResult.intent
            if (intent is Intent && !awaitingResult) {
                try {
                    awaitingResult = true
                    launcher.launch(intent)
                    true
                } catch (_: Throwable) {
                    awaitingResult = false
                    false
                }
            } else {
                false
            }
        }
    }
}
