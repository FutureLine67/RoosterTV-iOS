package com.nuvio.app.features.livetv.ui

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyPage
import com.nuvio.app.features.livetv.ondemand.OnDemandTidyScope
import com.nuvio.app.features.livetv.ondemand.OnDemandTidySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect

/** Uses the actual screen/tab owner: stopping it cancels metadata; returning can retry it. */
internal suspend fun collectOnDemandTidyWhileStarted(
    lifecycle: Lifecycle,
    source: OnDemandTidySource,
    scope: OnDemandTidyScope,
    onPage: (OnDemandTidyPage) -> Unit,
    onFailure: () -> Unit,
) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        try {
            source.pages(scope, scope.user.vodTidyHidden).collect {
                currentCoroutineContext().ensureActive()
                onPage(it)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { onFailure() }
    }
}
