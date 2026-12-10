package com.nuvio.app.features.livetv.record

import com.sorrowblue.kmcifs.client.SmbClient
import com.sorrowblue.kmcifs.client.SmbConfig
import com.sorrowblue.kmcifs.client.SmbEncryptionPolicy
import com.sorrowblue.kmcifs.client.SmbShare as KmcifsSmbShare
import com.sorrowblue.kmcifs.client.auth.SmbCredentials
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readUTF8Line
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writeStringUtf8
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.darwin.NSObject
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

private class NetworkFolderException(message: String) : IllegalStateException(message)

internal object IosNetworkLibrary {
    private val smb = IosSmbConnection()
    private val server = IosNetworkRecordingServer()

    suspend fun list(config: NetworkFolderConfig): Map<String, String> {
        val result = smb.withShare(config) { share ->
            val metaDir = remotePath(config, NetworkLibrary.META_DIR)
            if (!share.exists(metaDir)) return@withShare emptyMap<String, String>()

            val recordings = LinkedHashMap<String, String>()
            share.listDirectory(metaDir)
                .asSequence()
                .filter { it.isDirectory && it.name != "." && it.name != ".." }
                .filter { !it.name.startsWith(".") && safeRecordingId(it.name) }
                .forEach { entry ->
                    val infoPath = "$metaDir/${entry.name}/info.json"
                    if (share.exists(infoPath)) {
                        runCatching { readSmallText(share, infoPath) }
                            .getOrNull()
                            ?.takeIf { it.isNotBlank() }
                            ?.let { recordings[entry.name] = it }
                    }
                }
            recordings
        }
        return result
    }

    fun playUrl(config: NetworkFolderConfig, id: String): String {
        if (!safeRecordingId(id)) return ""
        server.updateConfig(config)
        val port = runBlocking { server.ensureStarted() }
        return "http://127.0.0.1:$port/${encodePathPart(id)}/index.m3u8"
    }

    suspend fun delete(config: NetworkFolderConfig, id: String) {
        require(safeRecordingId(id)) { "The recording id is invalid" }
        smb.withShare(config) { share ->
            val metaDir = remotePath(config, "${NetworkLibrary.META_DIR}/$id")
            val indexPath = "$metaDir/join.idx"
            val index = if (share.exists(indexPath)) parseJoinIndex(readSmallText(share, indexPath)) else null

            index?.files
                ?.filter { it.onNetwork }
                ?.forEach { file ->
                    val path = remotePath(config, file.path)
                    if (share.exists(path)) share.deleteFile(path)
                    val part = "$path.part"
                    if (share.exists(part)) share.deleteFile(part)
                    val parent = path.substringBeforeLast('/', "")
                    if (parent.isNotEmpty() && share.exists(parent)) {
                        val children = share.listDirectory(parent).filter { it.name != "." && it.name != ".." }
                        if (children.isEmpty()) share.deleteDirectory(parent)
                    }
                }

            if (share.exists(metaDir)) share.deleteRecursively(metaDir)
        }
    }

    suspend fun rename(
        config: NetworkFolderConfig,
        recording: LiveTvRecording,
        title: String,
        isCurrent: () -> Boolean,
    ): String = smb.withShare(config) { share ->
        val id = recording.dir.removePrefix(NetworkLibrary.DIR_PREFIX)
        require(id == recording.id && safeRecordingId(id)) { RecordingRename.CHANGED }
        check(isCurrent()) { RecordingRename.FOLDER_CHANGED }
        val directory = remotePath(config, "${NetworkLibrary.META_DIR}/$id")
        val infoPath = "$directory/info.json"
        val before = readSmallText(share, infoPath)
        val renamed = RecordingRename.info(before, recording, title)
        val temporary = "$directory/info.rename-${Random.nextLong().toULong().toString(16)}.tmp"
        try {
            share.writeBytes(temporary, renamed.encodeToByteArray())
            check(isCurrent()) { RecordingRename.FOLDER_CHANGED }
            check(readSmallText(share, infoPath) == before) { RecordingRename.CHANGED }
            check(isCurrent()) { RecordingRename.FOLDER_CHANGED }
            share.rename(temporary, infoPath, replaceIfExists = true)
        } finally {
            runCatching { if (share.exists(temporary)) share.deleteFile(temporary) }
        }
        renamed
    }

    fun configChanged(config: NetworkFolderConfig?) {
        smb.configChanged(config)
        server.updateConfig(config)
    }

    suspend fun test(config: NetworkFolderConfig, onVpnWait: () -> Unit): String? = try {
        smb.withShare(config) { share ->
            ensureDirectories(share, safePath(config.path))
            val name = ".nuvio-test-${Random.nextLong().toULong().toString(16)}"
            val path = remotePath(config, name)
            val expected = ByteArray(64 * 1024) { (it % 251).toByte() }
            try {
                share.writeBytes(path, expected)
                val actual = readBytes(share, path, expected.size.toLong())
                if (!expected.contentEquals(actual)) throw NetworkFolderException("A test file couldn't be saved there in full")
            } finally {
                runCatching { if (share.exists(path)) share.deleteFile(path) }
            }
        }
        null
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        describe(e, config)
    }

    suspend fun shares(host: String, username: String, password: String): List<SmbShare> {
        val address = hostAndPort(host)
        val client = SmbClient.connect(
            host = address.first,
            port = address.second ?: 445,
            credentials = if (username.isBlank()) SmbCredentials.Anonymous
            else SmbCredentials(username = username.trim(), password = password),
            config = smbConfig,
        )
        try {
            return client.listShares(includeHidden = false)
                .filter { it.name.isNotBlank() && !it.name.endsWith("$") && it.type.toString().isDiskShareType() }
                .distinctBy { it.name.lowercase() }
                .sortedBy { it.name.lowercase() }
                .map { SmbShare(it.name, it.comment.orEmpty()) }
        } finally {
            client.closeSuspend()
        }
    }

    suspend fun folders(config: NetworkFolderConfig): List<String> = smb.withShare(config) { share ->
        val path = safePath(config.path)
        if (path.isNotEmpty() && !share.exists(path)) return@withShare emptyList()
        share.listDirectory(path)
            .filter { it.isDirectory && it.name != "." && it.name != ".." && !it.name.startsWith(".") }
            .map { it.name }
            .sortedBy { it.lowercase() }
    }

    suspend fun makeFolder(config: NetworkFolderConfig, name: String) {
        val relative = safePath(name).also { require(it.isNotEmpty()) { "Enter a folder name" } }
        smb.withShare(config) { share ->
            ensureDirectories(share, safePath(config.path))
            ensureDirectories(share, remotePath(config, relative))
        }
    }

    fun describe(error: Throwable, config: NetworkFolderConfig): String {
        val message = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        val upper = message.uppercase()
        val host = config.host
        return when {
            error is NetworkFolderException -> error.message ?: "The network folder didn't work"
            "STATUS_LOGON_FAILURE" in upper || "AUTHENTICATION" in upper || "LOGON" in upper ->
                "Wrong username or password for $host"
            "STATUS_ACCOUNT_DISABLED" in upper -> "That account is turned off on $host"
            "STATUS_PASSWORD_EXPIRED" in upper -> "That account's password has expired on $host"
            "STATUS_BAD_NETWORK_NAME" in upper ->
                "There's no shared folder called \"${config.share}\" on $host"
            "STATUS_ACCESS_DENIED" in upper || "ACCESS DENIED" in upper || "PERMISSION" in upper ->
                "That folder can't be saved to. Share it with Read/Write for this user"
            "STATUS_DISK_FULL" in upper || "NO SPACE" in upper ->
                "The network folder is full"
            "STATUS_OBJECT_PATH_NOT_FOUND" in upper || "STATUS_OBJECT_NAME_NOT_FOUND" in upper ->
                "That folder isn't there and couldn't be made"
            "STATUS_NOT_SUPPORTED" in upper ->
                "$host doesn't allow this. Make sure SMB 2 or 3 file sharing is turned on"
            "TIMED OUT" in upper || "TIMEOUT" in upper || "TIME OUT" in upper ->
                "$host didn't answer in time. Check it's awake and on the same network"
            "UNKNOWNHOST" in upper || "NAME OR SERVICE NOT KNOWN" in upper ->
                "Couldn't find \"$host\". Try the computer's IP address instead"
            "CONNECTION REFUSED" in upper || "NO ROUTE" in upper || "NETWORK UNREACHABLE" in upper ->
                "Couldn't reach $host. Check it's turned on and on the same network"
            "SMB_1" in upper || "SMB 1" in upper || "DIALECT" in upper ->
                "$host only offers old file sharing (SMB 1). Turn on SMB 2 or 3 on it"
            message.isNotBlank() -> "$host couldn't open the network folder ($message)"
            else -> "The network folder couldn't be reached"
        }
    }

    fun search(): Flow<NetworkSearchState> = channelFlow {
        val browser = NSNetServiceBrowser()
        val found = LinkedHashMap<String, FoundComputer>()
        val lock = Mutex()
        var searching = true
        val delegate = IosSmbSearchDelegate { host, name ->
            launch {
                val state = lock.withLock {
                    val old = found[host]
                    found[host] = FoundComputer(host, old?.name ?: name)
                    NetworkSearchState(
                        found = found.values.sortedWith(
                            compareBy<FoundComputer> { it.name == null }
                                .thenBy { it.name?.lowercase() }
                                .thenBy { it.host.lowercase() },
                        ),
                        searching = searching,
                    )
                }
                trySend(state)
            }
        }
        val initial = NetworkSearchState()
        trySend(initial)
        browser.delegate = delegate
        browser.searchForServicesOfType("_smb._tcp.", inDomain = "")
        try {
            delay(9.seconds)
        } finally {
            searching = false
            browser.stop()
            browser.delegate = null
            delegate.stop()
            val final = lock.withLock {
                NetworkSearchState(
                    found = found.values.sortedWith(
                        compareBy<FoundComputer> { it.name == null }
                            .thenBy { it.name?.lowercase() }
                            .thenBy { it.host.lowercase() },
                    ),
                    searching = false,
                )
            }
            trySend(final)
        }
    }.flowOn(Dispatchers.Main)

    private suspend fun ensureDirectories(share: KmcifsSmbShare, path: String) {
        var current = ""
        for (part in path.split('/').filter { it.isNotEmpty() }) {
            current = if (current.isEmpty()) part else "$current/$part"
            if (share.exists(current)) {
                if (!share.stat(current).isDirectory) throw NetworkFolderException("\"$current\" isn't a folder")
                continue
            }
            try {
                share.createDirectory(current)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (!share.exists(current) || !share.stat(current).isDirectory) throw e
            }
        }
    }

    private suspend fun readSmallText(share: KmcifsSmbShare, path: String): String =
        readBytes(share, path, MAX_TEXT_BYTES.toLong()).decodeToString()

    private suspend fun readBytes(share: KmcifsSmbShare, path: String, maxBytes: Long): ByteArray {
        val file = share.openRandomAccessFile(path, "r")
        try {
            val length = file.length
            if (length < 0 || length > maxBytes) throw NetworkFolderException("A network folder details file is too large")
            val bytes = ByteArray(length.toInt())
            file.seek(0)
            var read = 0
            while (read < bytes.size) {
                val n = file.read(bytes, read, bytes.size - read)
                if (n <= 0) break
                read += n
            }
            if (read != bytes.size) throw NetworkFolderException("A network folder details file couldn't be read in full")
            return bytes
        } finally {
            file.closeSuspend()
        }
    }

    private suspend fun ensureFileSize(share: KmcifsSmbShare, path: String): Long? {
        if (!share.exists(path)) return null
        val file = share.openRandomAccessFile(path, "r")
        return try { file.length } finally { file.closeSuspend() }
    }

    private suspend fun parseLocation(share: KmcifsSmbShare, config: NetworkFolderConfig, id: String, name: String): NetworkFileLocation? {
        val metaDir = remotePath(config, "${NetworkLibrary.META_DIR}/$id")
        val joinPath = "$metaDir/join.idx"
        if (share.exists(joinPath)) {
            val index = parseJoinIndex(readSmallText(share, joinPath))
            val piece = index?.pieces?.get(name)
            if (piece != null) {
                val file = index.files.firstOrNull { it.number == piece.fileNumber }
                if (file?.onNetwork == true) {
                    val path = remotePath(config, file.path)
                    return NetworkFileLocation(path, piece.offset, piece.length)
                }
            }
        }
        val path = "$metaDir/$name"
        val size = ensureFileSize(share, path) ?: return null
        return NetworkFileLocation(path, 0, size)
    }

    private fun remotePath(config: NetworkFolderConfig, relative: String): String {
        val root = safePath(config.path)
        val child = safePath(relative)
        return listOf(root, child).filter { it.isNotEmpty() }.joinToString("/")
    }

    private fun safePath(path: String): String {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        require(parts.none { it == "." || it == ".." || '\u0000' in it }) { "The network folder path is invalid" }
        return parts.joinToString("/")
    }

    private fun safeRecordingId(id: String): Boolean =
        id.isNotBlank() && id != "." && id != ".." && '/' !in id && '\\' !in id && ".." !in id && '\u0000' !in id

    private fun encodePathPart(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val valueByte = byte.toInt() and 0xFF
            val char = valueByte.toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
                append(char)
            } else {
                append('%')
                append("0123456789ABCDEF"[valueByte shr 4])
                append("0123456789ABCDEF"[valueByte and 0x0F])
            }
        }
    }

    private fun hostAndPort(value: String): Pair<String, Int?> {
        val host = value.trim()
        if (host.startsWith("[")) {
            val close = host.indexOf(']')
            if (close > 0) {
                val port = host.substring(close + 1).removePrefix(":").toIntOrNull()
                return host.substring(1, close) to port
            }
        }
        if (host.count { it == ':' } == 1) {
            val port = host.substringAfter(':').toIntOrNull()
            if (port != null) return host.substringBefore(':') to port
        }
        return host to null
    }

    private fun String.isDiskShareType(): Boolean {
        val value = trim().lowercase()
        return value == "0" || "disk" in value
    }

    private fun hexDigit(char: Char): Int = when (char) {
        in '0'..'9' -> char.code - '0'.code
        in 'a'..'f' -> char.code - 'a'.code + 10
        in 'A'..'F' -> char.code - 'A'.code + 10
        else -> -1
    }

    private fun decodePathPart(value: String): String {
        val bytes = ArrayList<Byte>(value.length)
        var at = 0
        while (at < value.length) {
            if (value[at] == '%' && at + 2 < value.length) {
                val high = hexDigit(value[at + 1])
                val low = hexDigit(value[at + 2])
                if (high >= 0 && low >= 0) {
                    bytes += ((high shl 4) or low).toByte()
                    at += 3
                    continue
                }
            }
            val start = at
            at += if (value[at].code in 0xD800..0xDBFF && at + 1 < value.length && value[at + 1].code in 0xDC00..0xDFFF) 2 else 1
            value.substring(start, at).encodeToByteArray().forEach { bytes += it }
        }
        return ByteArray(bytes.size) { bytes[it] }.decodeToString()
    }

    private fun contentType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "m3u8" -> "application/vnd.apple.mpegurl"
        "ts" -> "video/mp2t"
        "m4s", "mp4" -> "video/mp4"
        "aac" -> "audio/aac"
        else -> "application/octet-stream"
    }

    private fun parseJoinIndex(text: String): IosJoinIndex? {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != "NUVIO-JOIN 1") return null
        val files = LinkedHashMap<Int, IosJoinFile>()
        val pieces = HashMap<String, IosJoinPiece>()
        for (line in lines.drop(1)) {
            val fields = line.split('\t')
            when (fields.firstOrNull()) {
                "F" -> if (fields.size >= 5) {
                    val number = fields[1].toIntOrNull()
                    val path = fields.drop(4).joinToString("\t")
                    if (number != null && path.isNotBlank() && runCatching { safePath(path) }.isSuccess) {
                        files[number] = IosJoinFile(number, fields[2] == "N", path)
                    }
                }
                "P" -> if (fields.size >= 5) {
                    val number = fields[2].toIntOrNull()
                    val offset = fields[3].toLongOrNull()
                    val length = fields[4].toLongOrNull()
                    if (number != null && offset != null && length != null && offset >= 0 && length >= 0) {
                        pieces[fields[1]] = IosJoinPiece(number, offset, length)
                    }
                }
            }
        }
        return IosJoinIndex(files.values.toList(), pieces)
    }

    private data class IosJoinFile(val number: Int, val onNetwork: Boolean, val path: String)
    private data class IosJoinPiece(val fileNumber: Int, val offset: Long, val length: Long)
    private data class IosJoinIndex(val files: List<IosJoinFile>, val pieces: Map<String, IosJoinPiece>)
    private data class NetworkFileLocation(val path: String, val offset: Long, val length: Long)

    private class IosSmbConnection {
        data class Session(val config: NetworkFolderConfig, val client: SmbClient, val share: KmcifsSmbShare)

        private val stateLock = kotlinx.atomicfu.locks.SynchronizedObject()
        private val createLock = Mutex()
        private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var session: Session? = null

        suspend fun <T> withShare(config: NetworkFolderConfig, block: suspend (KmcifsSmbShare) -> T): T {
            val current = connect(config)
            return block(current.share)
        }

        suspend fun connect(config: NetworkFolderConfig): Session {
            val existing = synchronized(stateLock) {
                session?.takeIf { it.config == config && !it.client.isClosed && !it.share.isClosed }
            }
            if (existing != null) return existing
            return createLock.withLock {
                val stillCurrent = synchronized(stateLock) {
                    session?.takeIf { it.config == config && !it.client.isClosed && !it.share.isClosed }
                }
                if (stillCurrent != null) return@withLock stillCurrent

                val (host, port) = hostAndPort(config.host)
                val client = SmbClient.connect(
                    host = host,
                    port = port ?: 445,
                    credentials = if (config.username.isBlank()) SmbCredentials.Anonymous else SmbCredentials(
                        username = config.username.trim(),
                        password = config.password,
                        domain = config.domain.ifBlank { "" },
                    ),
                    config = smbConfig,
                )
                try {
                    val share = client.connectShare(config.share)
                    val next = Session(config, client, share)
                    val oldSession = synchronized(stateLock) {
                        session.also { session = next }
                    }
                    oldSession?.close()
                    next
                } catch (e: Throwable) {
                    client.closeSuspend()
                    throw e
                }
            }
        }

        fun configChanged(config: NetworkFolderConfig?) {
            val oldSession = synchronized(stateLock) {
                if (session?.config != config) session.also { session = null } else null
            }
            oldSession?.let { stale -> closeScope.launch { stale.close() } }
        }

        private suspend fun Session.close() {
            runCatching { share.closeSuspend() }
            runCatching { client.closeSuspend() }
        }
    }

    private class IosSmbSearchDelegate(
        private val onFound: (String, String?) -> Unit,
    ) : NSObject(), NSNetServiceBrowserDelegateProtocol {
        private val resolvers = mutableListOf<IosSmbServiceResolver>()
        private val services = mutableListOf<NSNetService>()

        override fun netServiceBrowser(
            browser: NSNetServiceBrowser,
            didFindService: NSNetService,
            moreComing: Boolean,
        ) {
            val resolver = IosSmbServiceResolver(didFindService.name, onFound)
            resolvers += resolver
            services += didFindService
            didFindService.delegate = resolver
            didFindService.resolveWithTimeout(3.0)
        }

        fun stop() {
            services.forEach {
                it.delegate = null
                it.stop()
            }
            services.clear()
            resolvers.clear()
        }
    }

    private class IosSmbServiceResolver(
        private val name: String,
        private val onFound: (String, String?) -> Unit,
    ) : NSObject(), NSNetServiceDelegateProtocol {
        override fun netServiceDidResolveAddress(sender: NSNetService) {
            val host = sender.hostName?.trim()?.trimEnd('.')?.takeIf { it.isNotBlank() } ?: return
            onFound(host, name.takeIf { it.isNotBlank() })
            sender.delegate = null
        }
    }

    private class IosNetworkRecordingServer {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val startLock = Mutex()
        @Volatile private var selector: SelectorManager? = null
        @Volatile private var listener: ServerSocket? = null
        @Volatile private var port: Int? = null
        @Volatile private var currentConfig: NetworkFolderConfig? = null

        suspend fun ensureStarted(): Int {
            port?.let { return it }
            return startLock.withLock {
                port?.let { return@withLock it }
                val activeSelector = SelectorManager(Dispatchers.Default)
                val socket = aSocket(activeSelector).tcp().bind(InetSocketAddress("127.0.0.1", 0))
                val boundPort = (socket.localAddress as InetSocketAddress).port
                selector = activeSelector
                listener = socket
                port = boundPort
                scope.launch { accept(socket) }
                boundPort
            }
        }

        fun updateConfig(config: NetworkFolderConfig?) {
            currentConfig = config
        }

        private suspend fun accept(server: ServerSocket) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: return
                scope.launch {
                    try {
                        serve(client)
                    } catch (_: Throwable) {
                    } finally {
                        client.close()
                    }
                }
            }
        }

        private suspend fun serve(client: Socket) {
            val input = client.openReadChannel()
            val output = client.openWriteChannel(autoFlush = true)
            val request = input.readUTF8Line() ?: return
            var rangeStart = -1L
            var rangeEnd = -1L
            var suffixLength = -1L
            var rangeRequested = false
            var invalidRange = false
            while (true) {
                val line = input.readUTF8Line() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeRequested = true
                    val match = Regex("""bytes=(\d*)-(\d*)""").matchEntire(line.substringAfter(':').trim())
                    val from = match?.groupValues?.get(1).orEmpty()
                    val to = match?.groupValues?.get(2).orEmpty()
                    invalidRange = match == null || from.isEmpty() && to.isEmpty()
                    if (!invalidRange && from.isEmpty()) {
                        suffixLength = to.toLongOrNull() ?: -1L
                        invalidRange = suffixLength < 0
                    } else if (!invalidRange) {
                        rangeStart = from.toLongOrNull() ?: -1L
                        rangeEnd = to.toLongOrNull() ?: -1L
                        invalidRange = rangeStart < 0 || to.isNotEmpty() && rangeEnd < 0
                    }
                }
            }

            val requestParts = request.split(' ')
            val method = requestParts.getOrNull(0).orEmpty()
            val target = requestParts.getOrNull(1)?.substringBefore('?')?.trimStart('/').orEmpty()
            val components = target.split('/').map(::decodePathPart)
            val id = components.getOrNull(0).orEmpty()
            val name = components.getOrNull(1).orEmpty()
            if (components.size != 2 || !safeRecordingId(id) || name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..") || '\u0000' in name) {
                respond(output, "404 Not Found")
                return
            }
            val config = currentConfig ?: run {
                respond(output, "503 Service Unavailable")
                return
            }
            val session = try {
                smb.connect(config)
            } catch (_: Throwable) {
                respond(output, "503 Service Unavailable")
                return
            }
            val head = method.equals("HEAD", ignoreCase = true)
            if (name.endsWith(".m3u8", ignoreCase = true)) {
                val path = remotePath(config, "${NetworkLibrary.META_DIR}/$id/$name")
                val text = try {
                    if (!session.share.exists(path)) {
                        respond(output, "404 Not Found")
                        return
                    }
                    readSmallText(session.share, path)
                } catch (_: Throwable) {
                    respond(output, "503 Service Unavailable")
                    return
                }
                val body = if (!text.contains("#EXT-X-ENDLIST") && !text.contains("#EXT-X-START") && !text.contains("#EXT-X-STREAM-INF")) {
                    text.replaceFirst("#EXTM3U", "#EXTM3U\n#EXT-X-START:TIME-OFFSET=0,PRECISE=YES")
                } else text
                val bytes = body.encodeToByteArray()
                output.writeStringUtf8(
                    "HTTP/1.1 200 OK\r\nContent-Type: ${contentType(name)}\r\nContent-Length: ${bytes.size}\r\n" +
                        "Cache-Control: no-cache\r\nConnection: close\r\n\r\n",
                )
                if (!head) output.writeFully(bytes, 0, bytes.size)
                output.flush()
                return
            }

            val location = try {
                parseLocation(session.share, config, id, name)
            } catch (_: Throwable) {
                respond(output, "503 Service Unavailable")
                return
            } ?: run {
                respond(output, "404 Not Found")
                return
            }
            if (location.offset < 0 || location.length < 0) {
                respond(output, "404 Not Found")
                return
            }
            val file = try {
                session.share.openRandomAccessFile(location.path, "r")
            } catch (_: Throwable) {
                respond(output, "503 Service Unavailable")
                return
            }
            try {
                val available = (file.length - location.offset).coerceAtLeast(0).coerceAtMost(location.length)
                if (invalidRange || (rangeRequested && suffixLength == 0L)) {
                    output.writeStringUtf8("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$available\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    output.flush()
                    return
                }
                val start = when {
                    !rangeRequested -> 0L
                    suffixLength >= 0 -> (available - suffixLength).coerceAtLeast(0)
                    else -> rangeStart
                }
                val requestedEnd = if (rangeEnd >= 0) rangeEnd.coerceAtMost(available - 1) else available - 1
                if (rangeRequested && (start >= available || requestedEnd < start)) {
                    output.writeStringUtf8("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$available\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    output.flush()
                    return
                }
                val count = (requestedEnd - start + 1).coerceAtLeast(0)
                val status = if (rangeRequested) "206 Partial Content" else "200 OK"
                output.writeStringUtf8(
                    "HTTP/1.1 $status\r\nContent-Type: ${contentType(name)}\r\nContent-Length: $count\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        (if (rangeRequested) "Content-Range: bytes $start-${start + count - 1}/$available\r\n" else "") +
                        "Connection: close\r\n\r\n",
                )
                if (!head && count > 0) {
                    file.seek(location.offset + start)
                    val buffer = ByteArray(256 * 1024)
                    var left = count
                    while (left > 0) {
                        val n = file.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (n <= 0) break
                        output.writeFully(buffer, 0, n)
                        left -= n
                    }
                }
                output.flush()
            } finally {
                file.closeSuspend()
            }
        }

        private suspend fun respond(output: ByteWriteChannel, status: String) {
            output.writeStringUtf8("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            output.flush()
        }
    }

    private val smbConfig = SmbConfig(
        encryptionPolicy = SmbEncryptionPolicy.NEGOTIATE,
        preferEncryption = false,
        connectTimeout = 20.seconds,
        requestTimeout = 45.seconds,
    )

    private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
}
