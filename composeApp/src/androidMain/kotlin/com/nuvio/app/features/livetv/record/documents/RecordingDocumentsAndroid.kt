package com.nuvio.app.features.livetv.record.documents

import android.content.Context
import android.net.Uri
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState

/** The UI receives descriptions; the registry/URI/owner marker never enters preferences/backup. */
internal object RecordingDocumentsAndroid {
    private val lock = Any()
    private var instance: AndroidRecordingDocumentBackend? = null
    @Volatile private var cached = emptyMap<String, RecordingDocumentChoice>()
    private var cacheVersion = 0L

    internal fun backend(context: Context): AndroidRecordingDocumentBackend = synchronized(lock) {
        instance ?: AndroidRecordingDocumentBackend(context.applicationContext,
            RecordingDocumentRegistry(AndroidRecordingDocumentStore(context.applicationContext.filesDir)),
            RecordingDocumentCommercialBoundary).also { instance = it }
    }
    fun cachedChoice(id: String): RecordingDocumentChoice? = cached[id]
    internal fun readyChoices() = cached.values.filter { it.ready && it.freeBytes != null }.map {
        com.nuvio.app.features.livetv.record.RecordingStorageChoice(it.id, it.label, it.id, checkNotNull(it.freeBytes))
    }

    suspend fun registerTree(context: Context, tree: Uri, expectedProfile: Int, reconnectId: String?,
        current: () -> Boolean): RecordingDocumentRegistrationResult {
        val epoch = LiveTvPreferences.activeProfileGeneration
        val account = ProfileRepository.state.value.activeProfile?.let { it.userId to it.id }
        val authenticatedUser = (AuthRepository.state.value as? AuthState.Authenticated)?.userId
        val job = currentCoroutineContext()
        fun admitted() = job.isActive && expectedProfile > 0 && current() &&
            (AuthRepository.state.value as? AuthState.Authenticated)?.userId == authenticatedUser &&
            expectedProfile == LiveTvPreferences.activeProfile.value && expectedProfile == ProfileRepository.activeProfileId &&
            LiveTvPreferences.activeProfileGeneration == epoch &&
            ProfileRepository.state.value.activeProfile?.let { it.userId to it.id } == account
        if (!admitted()) return RecordingDocumentRegistrationResult.Rejected(RecordingDocumentDenial.CHANGED)
        return try {
            val choice = backend(context).register(tree, reconnectId, ::admitted)
            if (!admitted()) RecordingDocumentRegistrationResult.Rejected(RecordingDocumentDenial.CHANGED)
            else {
                synchronized(lock) { cacheVersion++; cached = cached + (choice.id to choice) }
                RecordingDocumentRegistrationResult.Ready(choice)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            RecordingDocumentRegistrationResult.Rejected((error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.IO_FAILED)
        }
    }

    suspend fun choices(context: Context, current: () -> Boolean): List<RecordingDocumentChoice> = withContext(Dispatchers.Default) {
        val job = currentCoroutineContext()
        val version = synchronized(lock) { ++cacheVersion }
        val result = backend(context).choices { job.isActive && current() }
        if (job.isActive && current()) synchronized(lock) { if (version == cacheVersion) cached = result.associateBy { it.id } }
        result
    }
}
