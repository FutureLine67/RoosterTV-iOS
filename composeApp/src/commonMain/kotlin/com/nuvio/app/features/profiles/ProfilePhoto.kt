package com.nuvio.app.features.profiles

import com.nuvio.app.core.network.ROOSTER_ORIGIN
import androidx.compose.runtime.Composable
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlin.uuid.Uuid

internal const val MAX_PHOTO_BYTES = 1536 * 1024

@Composable
internal expect fun rememberProfilePhotoPicker(onResult: (Result<ByteArray?>) -> Unit): () -> Unit

internal fun profilePhotoType(bytes: ByteArray): String? {
    if (bytes.size !in 12..MAX_PHOTO_BYTES) return null
    fun match(offset: Int, signature: String) = signature.indices.all {
        bytes[offset + it] == signature[it].code.toByte()
    }
    return when {
        match(0, "\u0089PNG\r\n\u001a\n") -> "png"
        match(0, "\u00ff\u00d8\u00ff") -> "jpeg"
        match(0, "GIF87a") || match(0, "GIF89a") -> "gif"
        match(0, "RIFF") && match(8, "WEBP") -> "webp"
        else -> null
    }
}

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal suspend fun uploadProfilePhoto(owner: String, index: Int, bytes: ByteArray): String {
    val account = AuthRepository.state.value as? AuthState.Authenticated
    require(account != null && !account.isAnonymous && account.userId == owner && index > 0)
    val server = ServerConfigurationRepository.active.value
    require(server.backendUrl.trimEnd('/') == ROOSTER_ORIGIN)
    val type = requireNotNull(profilePhotoType(bytes))
    val path = "$owner/$index/${Uuid.random()}.$type"
    SupabaseProvider.client.storage["avatars"].upload(path, bytes) {
        contentType = ContentType("image", type)
    }
    check(AuthRepository.state.value == account && ServerConfigurationRepository.active.value == server)
    return avatarStorageUrl(path)
}
