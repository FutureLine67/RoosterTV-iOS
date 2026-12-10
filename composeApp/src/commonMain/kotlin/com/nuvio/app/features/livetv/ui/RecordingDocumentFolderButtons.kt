package com.nuvio.app.features.livetv.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.features.livetv.record.documents.RecordingDocumentChoice
import com.nuvio.app.features.livetv.record.documents.rememberRecordingDocumentPicker
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun RecordingDocumentFolderButtons(
    expectedProfile: Int,
    reconnectId: String?,
    onChosen: (RecordingDocumentChoice) -> Unit,
) {
    val picker = rememberRecordingDocumentPicker(expectedProfile, onChosen) ?: return
    if (picker.busy) Text(stringResource(Res.string.livetv_rec_document_preparing), style = MaterialTheme.typography.bodySmall)
    DialogButtons {
        if (reconnectId != null) DialogButton(text = stringResource(Res.string.livetv_rec_document_reconnect),
            enabled = !picker.busy, onClick = { picker.launch(reconnectId) })
        DialogButton(text = stringResource(Res.string.livetv_rec_document_choose),
            enabled = !picker.busy, onClick = { picker.launch() })
    }
}
