package com.nuvio.app.features.livetv.record.documents

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private class LocalRecordingTree : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent = super.createIntent(context, input)
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
}

private fun pickerAccount(): String = ProfileRepository.state.value.let { state ->
    val profile = state.activeProfile
    if (!state.isLoaded || profile == null) "" else "${profile.userId}|${profile.id}"
}

@Composable
internal actual fun rememberRecordingDocumentPicker(
    expectedProfile: Int,
    onChosen: (RecordingDocumentChoice) -> Unit,
): RecordingDocumentPicker? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val screenActive = LocalScreenActive.current
    // Capture the actual request identity, not a delegated getter that adopts a new profile.
    val account = pickerAccount()
    val selection = LiveTvPreferences.currentSettings().recordingStorage
    val generation by LiveTvPreferences.activeProfileGenerationFlow.collectAsStateWithLifecycle()
    val owner = remember(expectedProfile, account, selection, generation, lifecycle, screenActive) {
        RecordingDocumentPickerOwner(expectedProfile, account, selection, generation,
            { LiveTvPreferences.activeProfile.value.takeIf { it == ProfileRepository.activeProfileId } ?: -1 },
            ::pickerAccount, { LiveTvPreferences.currentSettings().recordingStorage }, { LiveTvPreferences.activeProfileGeneration },
            { ProfileRepository.state.value })
    }
    val resumed = remember(owner) { atomic(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var ticket by remember(owner) { mutableStateOf<RecordingDocumentPickerOwner.Ticket?>(null) }
    var work by remember(owner) { mutableStateOf<Job?>(null) }
    val callback = rememberUpdatedState(onChosen)
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(Res.string.livetv_rec_document_picker_unavailable)
    val denied = stringResource(Res.string.livetv_rec_document_folder_unsupported)
    val failed = stringResource(Res.string.livetv_rec_document_folder_failed)
    SideEffect { owner.visible(screenActive) }
    DisposableEffect(owner, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed.value = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            // Opening the system picker pauses this activity before a result exists. Retain
            // that ticket; a validation already in flight must stop on backgrounding.
            if (!resumed.value) work?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { owner.close(); work?.cancel(); lifecycle.removeObserver(observer) }
    }
    val launcher = rememberLauncherForActivityResult(remember { LocalRecordingTree() }) { uri ->
        val request = ticket ?: return@rememberLauncherForActivityResult
        if (uri == null || !owner.current(request)) {
            owner.finish(request); ticket = null
            return@rememberLauncherForActivityResult
        }
        work = scope.launch {
            try {
                // Activity Result can be dispatched before onResume. Never register a tree
                // while a background or retained tab is the only remaining owner.
                lifecycle.withResumed { }
                resumed.value = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                fun current() = resumed.value && owner.current(request)
                if (!current() || !DocumentsContract.isTreeUri(uri)) return@launch
                // Registration owns persistent-grant acquisition, proof, acknowledgment and
                // exact rollback together. The picker cannot strand a grant before it runs.
                when (val result = RecordingDocumentsAndroid.registerTree(context, uri, expectedProfile, request.reconnectId, ::current)) {
                    is RecordingDocumentRegistrationResult.Ready -> if (current()) callback.value(result.choice)
                    is RecordingDocumentRegistrationResult.Rejected -> if (current()) NuvioToastController.show(
                        if (result.reason in setOf(RecordingDocumentDenial.UNSUPPORTED_PROVIDER, RecordingDocumentDenial.READ_ONLY,
                                RecordingDocumentDenial.NOT_SEEKABLE, RecordingDocumentDenial.UNKNOWN_CAPACITY)) denied else failed)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (owner.current(request)) NuvioToastController.show(failed) }
            finally { owner.finish(request); if (ticket === request) ticket = null; work = null }
        }
    }
    return object : RecordingDocumentPicker {
        override val busy: Boolean get() = ticket != null
        override fun launch(reconnectId: String?) {
            if (!resumed.value) return
            val request = owner.begin(reconnectId) ?: return
            ticket = request
            if (!owner.current(request)) { owner.finish(request); ticket = null; return }
            try { launcher.launch(null) }
            catch (_: Exception) {
                owner.finish(request); ticket = null
                NuvioToastController.show(unavailable)
            }
        }
    }
}
