package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState

@Composable
internal actual fun rememberGuideFilePicker(onResult: (Result<String?>) -> Unit): () -> Unit {
    val latestResult = rememberUpdatedState(onResult)
    return { latestResult.value(Result.failure(BackupFilePickerUnavailable())) }
}
