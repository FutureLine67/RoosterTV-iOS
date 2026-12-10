package com.nuvio.app.features.livetv.record.documents

import androidx.compose.runtime.Composable

/** No picker or recording-document backend is fabricated on unsupported platforms. */
@Composable
internal expect fun rememberRecordingDocumentPicker(
    expectedProfile: Int,
    onChosen: (RecordingDocumentChoice) -> Unit,
): RecordingDocumentPicker?
