package com.nuvio.app.features.livetv.record

import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** Prevent automatic screen lock from repeatedly cancelling a long foreground export. */
@Composable
internal fun RecordingOptimizationAwake() {
    val jobs by RecordingOptimization.state.collectAsState()
    if (jobs.values.any { it.phase == "CONVERTING" }) {
        AndroidView(
            factory = { View(it).apply { keepScreenOn = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } },
            modifier = Modifier.size(0.dp),
        )
    }
}
