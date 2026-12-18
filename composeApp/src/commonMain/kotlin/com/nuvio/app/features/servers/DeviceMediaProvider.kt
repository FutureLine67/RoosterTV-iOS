package com.nuvio.app.features.servers

import androidx.compose.runtime.Composable
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.home.MetaPreview

internal data class ImportedFile(val name: String, val url: String, val bytes: Long)
internal expect fun importedFiles(folder: String): List<ImportedFile>
@Composable
internal expect fun rememberMediaImport(onResult: (Result<String>) -> Unit): () -> Unit

internal fun supportedMediaName(name: String) =
    name.substringAfterLast('.', "").lowercase() in setOf("mkv", "mp4", "mov", "m4v", "avi", "webm", "mpg", "mpeg", "ts")

internal object DeviceMediaProvider : ServerProvider {
    override val id = "device-files"
    override val displayName = "Local files"
    override val capabilities = setOf(ServerCapability.SEARCH)
    override val minimumVersion = ""
    private val episode = Regex("""(?i)^(.+?)[ ._-]+S(\d{1,3})E(\d{1,4})(?:\b|[ ._-])""")
    private val movies = ServerLibrary("movies", "Movies", ServerMediaKind.MOVIE)
    private val series = ServerLibrary("series", "TV shows", ServerMediaKind.SERIES)

    override suspend fun libraries(session: ServerSession) = listOf(movies, series)

    private fun files(session: ServerSession) = importedFiles(session.token).filter { it.bytes > 0 && supportedMediaName(it.name) }
    private fun title(name: String) = name.substringBeforeLast('.').replace('.', ' ')
    private fun match(file: ImportedFile) = episode.find(title(file.name))
    private fun ref(session: ServerSession, item: String) = ServerItemRef(session.connection.id, item)
    private fun missing(): Nothing = throw ServerException(ServerFailure.NOT_FOUND)

    private fun titles(session: ServerSession, kind: ServerMediaKind): List<ServerTitle> {
        val result = linkedMapOf<String, ServerTitle>()
        for (file in files(session)) {
            val show = match(file)?.groupValues?.get(1)
            if ((kind == ServerMediaKind.SERIES) != (show != null)) continue
            val key = if (show == null) "file:"+file.name else "show:"+show
            result[key] = ServerTitle(MetaPreview(id = ref(session,key).encode(), type = kind.contentType, name = show ?: title(file.name)))
        }
        return result.values.sortedBy { it.preview.name.lowercase() }
    }

    override suspend fun libraryPage(session: ServerSession, library: ServerLibrary, start: Int, limit: Int): ServerPage<ServerTitle> {
        val all = titles(session, library.kind)
        return ServerPage(all.drop(start).take(limit), all.size)
    }

    override suspend fun search(session: ServerSession, kind: ServerMediaKind, libraries: List<ServerLibrary>, query: String, limit: Int) =
        if (libraries.any { it.kind == kind }) titles(session,kind).filter { it.preview.name.contains(query,true) }.take(limit) else emptyList()

    override suspend fun details(session: ServerSession, itemId: String): ServerItemDetails {
        val id = ref(session,itemId).encode()
        if (itemId.startsWith("file:")) {
            val file = files(session).firstOrNull { "file:"+it.name == itemId } ?: missing()
            return ServerItemDetails(MetaDetails(id=id,type="movie",name=title(file.name)), TrackingExternalIds())
        }
        val show = itemId.removePrefix("show:")
        val videos = files(session).mapNotNull { file ->
            val groups = match(file)?.groupValues ?: return@mapNotNull null
            if (groups[1] != show) return@mapNotNull null
            MetaVideo(id=ref(session,"file:"+file.name).encode(),title=title(file.name),season=groups[2].toInt(),episode=groups[3].toInt())
        }.sortedWith(compareBy({ it.season }, { it.episode }))
        if (videos.isEmpty()) missing()
        return ServerItemDetails(MetaDetails(id=id,type="series",name=show,videos=videos), TrackingExternalIds())
    }

    override suspend fun candidates(session: ServerSession, itemId: String): List<ServerCandidate> {
        val file = files(session).firstOrNull { "file:"+it.name == itemId } ?: return emptyList()
        return listOf(ServerCandidate(ServerPlaybackTarget(ref(session,itemId),null),file.name,null,file.name,file.bytes))
    }

    override suspend fun preparePlayback(session: ServerSession, request: ServerPlaybackRequest): ServerPlaybackSession {
        val file = files(session).firstOrNull { "file:"+it.name == request.target.item.itemId } ?: missing()
        return ServerPlaybackSession(request.target,file.name,file.url,emptyMap(),emptyList(),null,ServerPlayMethod.DIRECT_PLAY)
    }
}
