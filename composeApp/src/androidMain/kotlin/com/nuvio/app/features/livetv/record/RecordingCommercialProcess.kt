package com.nuvio.app.features.livetv.record

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the actual child until exit, even when cancellation interrupts the caller. Cleanup may
 * never delete its workspace or release the shared recording lock while that child is alive. */
internal class RecordingCommercialChild(private val child: Process, private val forceOwned: () -> Unit) {
    private fun exited(): Boolean = try { child.exitValue(); true } catch (_: IllegalThreadStateException) { false }
    suspend fun await(budgetMs: Long, current: () -> Boolean, tick: () -> Unit): Int {
        val began = System.nanoTime()
        try {
            runCatching { child.outputStream.close() }
            while (!exited()) {
                currentCoroutineContext().ensureActive()
                check(current()) { "Commercial scan admission changed" }
                check((System.nanoTime() - began) / 1_000_000 < budgetMs) { "Commercial scan timed out" }
                tick()
                delay(250)
            }
            return child.exitValue()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                if (!exited()) child.destroy()
                var ticks = 0
                while (!exited()) {
                    // Android's Process.destroyForcibly can inherit the default destroy()
                    // implementation. Escalation must signal this exact owned child itself.
                    if (++ticks >= 10) runCatching(forceOwned)
                    delay(25)
                }
                child.waitFor()
                runCatching { child.outputStream.close() }
                runCatching { child.inputStream.close() }
                runCatching { child.errorStream.close() }
            }
        }
    }
}

/** Binds escalation to the first proved child generation, never a later pid-file replacement. */
internal class RecordingCommercialPidLease(
    private val read: () -> Identity?,
    private val signal: (Int) -> Unit,
) {
    internal data class Identity(val pid: Int, val startTicks: String)
    private var bound: Identity? = null
    fun force(): Boolean {
        val found = read()?.takeIf { it.pid > 1 && it.startTicks.toLongOrNull()?.let { ticks -> ticks > 0 } == true } ?: return false
        val expected = bound ?: found.also { bound = it }
        if (found != expected || read() != expected) return false
        signal(expected.pid)
        return true
    }
}

internal object RecordingCommercialProcess {
    private const val MIN_FREE = 64L * 1024 * 1024
    private const val MAX_SCRATCH = 16L * 1024 * 1024

    fun binary(context: Context): File = File(context.applicationInfo.nativeLibraryDir, "libnuvio_comskip.so")
    fun ready(context: Context): Boolean = runCatching {
        if (!RecordingOptimizationPlatform.foreground.value) return false
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val state = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) <= 0 ||
            state !in setOf(BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL)) return false
        if (!battery.hasExtra(BatteryManager.EXTRA_TEMPERATURE) || battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 1000) >= 400) return false
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        if (power.isPowerSaveMode || (Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE)) return false
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val memory = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        !memory.lowMemory && memory.availMem >= 128L * 1024 * 1024
    }.getOrDefault(false)

    suspend fun scan(context: Context, input: RecordingCommercialFiles.Input, durationMs: Long,
        current: () -> Boolean, progress: (Int) -> Unit): String = withContext(Dispatchers.IO) {
        check(current() && ready(context))
        val binary = binary(context)
        check(binary.isFile && binary.canExecute()) { "Commercial detector is missing from this build" }
        val parent = File(context.cacheDir.canonicalFile, "commercial-scans").apply { mkdirs() }
        check(parent.absoluteFile == parent.canonicalFile && parent.canonicalFile.parentFile == context.cacheDir.canonicalFile)
        check(OsConstants.S_ISDIR(Os.lstat(parent.absolutePath).st_mode))
        check(parent.usableSpace >= MIN_FREE)
        val nonce = UUID.randomUUID().toString()
        val work = File(parent, nonce)
        check(work.mkdir() && work.canonicalFile.parentFile == parent)
        val workspace = RecordingCommercialWorkspace(parent, work, nonce)
        val owner = workspace.owner
        val linkedInput = File(work, "recording." + input.media.extension.lowercase())
        val lowMemory = AtomicBoolean(false)
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() { lowMemory.set(true) }
            override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) lowMemory.set(true) }
        }
        var child: Process? = null
        try {
            // Setup is part of this owned lifetime, including an empty/partial owner write.
            workspace.initialize { it.writeText(nonce) }
            check(owner.readText() == nonce && current())
            Os.symlink(input.media.absolutePath, linkedInput.absolutePath)
            val ini = File(work, "comskip.ini")
            ini.writeText("output_edl=1\nedl_skip_field=0\nedl_offset=0\noutput_default=1\nverbose=0\n")
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val threads = if (am.isLowRamDevice) 1 else 2
            check(current() && ready(context))
            context.registerComponentCallbacks(callbacks)
            val process = ProcessBuilder(binary.absolutePath, "--threads=$threads", "--ini=${ini.name}", "--output=.", linkedInput.name)
                .directory(work).redirectErrorStream(true).apply {
                    environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                }.start()
            child = process
            // The reviewed wrapper redirects both output streams to /dev/null on API24+.
            // No process log can grow an app buffer or disclose a recording's path.
            val signals = RecordingCommercialPidLease(
                read = { if (runCatching { process.exitValue(); true }.getOrDefault(false)) null else ownedChild(work, binary, workspace) },
                signal = { pid -> Os.kill(pid, OsConstants.SIGKILL) },
            )
            val result = RecordingCommercialChild(process) { signals.force(); Unit }.await(
                RecordingCommercialScanProof.budgetMs(durationMs),
                current = { current() && !lowMemory.get() && ready(context) },
                tick = {
                    check(work.usableSpace >= MIN_FREE && owner.readText() == nonce)
                    val files = work.listFiles() ?: error("Commercial workspace disappeared")
                    check(files.size <= 32)
                    var bytes = 0L
                    for (file in files) {
                        val stat = Os.lstat(file.absolutePath)
                        if (file == linkedInput) check(OsConstants.S_ISLNK(stat.st_mode) && Os.readlink(file.absolutePath) == input.media.absolutePath)
                        else {
                            check(OsConstants.S_ISREG(stat.st_mode) && !OsConstants.S_ISLNK(stat.st_mode))
                            bytes += stat.st_size
                            check(bytes <= MAX_SCRATCH)
                        }
                    }
                    val p = File(work, "progress")
                    if (p.isFile && p.length() in 1..128) {
                        val fields = small(p, 128).trim().split(' ')
                        val frames = fields.getOrNull(0)?.toDoubleOrNull()
                        val fps = fields.getOrNull(1)?.toDoubleOrNull()
                        if (frames != null && fps != null && frames.isFinite() && fps.isFinite() && fps > 0 && durationMs > 0)
                            progress((frames * 100_000 / fps / durationMs).toInt().coerceIn(0, 99))
                    }
                })
            check(result == 0 && current()) { "Commercial detector did not complete" }
            val summary = summary(File(work, "recording.txt"))
            val edl = File(work, "recording.edl").let { if (it.exists()) small(it, RecordingCommercials.MAX_EDL_BYTES) else "" }
            RecordingCommercialScanProof.verified(summary, edl, durationMs)
        } finally {
            // await() keeps cancellation inside child retirement. A start/early setup failure
            // has no child, otherwise deletion below is allowed only after proven exit.
            val process = child
            val exited = process == null || runCatching { process.exitValue(); true }.getOrDefault(false)
            runCatching { context.unregisterComponentCallbacks(callbacks) }
            if (exited) workspace.cleanup(linkedInput, input.media.absolutePath)
        }
    }

    private fun small(file: File, limit: Int): String {
        val stat = Os.lstat(file.absolutePath)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 0..limit.toLong())
        file.inputStream().use { input ->
            val bytes = ByteArray(limit + 1)
            var size = 0
            while (size < bytes.size) {
                val read = input.read(bytes, size, bytes.size - size)
                if (read < 0) break
                size += read
            }
            check(size <= limit && size.toLong() == stat.st_size && file.length() == stat.st_size)
            return bytes.copyOf(size).decodeToString(throwOnInvalidSequence = true)
        }
    }

    private fun summary(file: File): String {
        val stat = Os.lstat(file.absolutePath)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 1..RecordingCommercialMetadata.MAX_INFO_BYTES.toLong())
        return file.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val byte = input.read()
                if (byte == -1 || byte == '\n'.code) break
                check(out.size() < RecordingCommercialScanProof.MAX_SUMMARY_BYTES)
                out.write(byte)
            }
            out.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }

    private fun ownedChild(work: File, binary: File, workspace: RecordingCommercialWorkspace): RecordingCommercialPidLease.Identity? = runCatching {
        if (!workspace.ownsProcessWorkspace()) return@runCatching null
        val file = File(work, "pid")
        if (!file.isFile || file.length() !in 1..24) return@runCatching null
        val pid = small(file, 24).trim().toIntOrNull()?.takeIf { it > 1 && it != android.os.Process.myPid() } ?: return@runCatching null
        val stat = File("/proc/$pid/stat").readText().substringAfterLast(") ").trim().split(Regex("\\s+"))
        val start = stat.getOrNull(19)?.takeIf { (it.toLongOrNull() ?: 0) > 0 } ?: return@runCatching null
        if (stat.getOrNull(1)?.toIntOrNull() != android.os.Process.myPid() ||
            Os.stat("/proc/$pid").st_uid != android.os.Process.myUid() ||
            Os.readlink("/proc/$pid/cwd") != work.absolutePath ||
            File(Os.readlink("/proc/$pid/exe")).canonicalFile != binary.canonicalFile ||
            !workspace.ownsProcessWorkspace()) return@runCatching null
        RecordingCommercialPidLease.Identity(pid, start)
    }.getOrNull()
}

/** The directory inode, rather than a possibly incomplete owner marker, owns setup cleanup.
 * This is private cache storage: unexpected directories/links or a replacement are retained. */
internal class RecordingCommercialWorkspace(private val parent: File, val work: File, private val nonce: String) {
    val owner = File(work, ".owner")
    private val parentProof = identity(parent).also { check(it.kind == 'd') }
    private val workProof = identity(work).also { check(it.kind == 'd' && work.parentFile == parent) }
    private var ownerProof: Identity? = null
    private var initialized = false

    fun initialize(write: (File) -> Unit) {
        check(current() && owner.createNewFile())
        ownerProof = identity(owner).also { check(it.kind == 'f') }
        write(owner)
        check(current() && identity(owner) == ownerProof && owner.readText() == nonce)
        initialized = true
    }

    private fun current(): Boolean = runCatching {
        work.parentFile == parent && identity(parent) == parentProof && identity(work) == workProof
    }.getOrDefault(false)

    fun ownsProcessWorkspace(): Boolean = runCatching {
        current() && initialized && ownerProof != null && identity(owner) == ownerProof &&
            owner.length() == nonce.length.toLong() && owner.readText() == nonce
    }.getOrDefault(false)

    fun cleanup(linkedInput: File? = null, linkedTarget: String? = null) {
        runCatching {
            check(current())
            val entries = checkNotNull(work.listFiles())
            val marker = ownerProof
            // A failed owner creation owns only an empty directory. A partial write owns
            // that exact regular marker inode, never an injected sibling or replacement.
            if (!initialized) {
                check(entries.all { it == owner && marker != null && identity(it) == marker })
            } else {
                check(marker != null && identity(owner) == marker && owner.length() == nonce.length.toLong() && owner.readText() == nonce)
            }
            val identities = entries.map { file ->
                check(file.parentFile == work)
                val proof = identity(file)
                check(proof.kind == 'f' || (initialized && file == linkedInput && proof.kind == 'l' &&
                    linkedTarget != null && Os.readlink(file.absolutePath) == linkedTarget))
                file to proof
            }
            // All inspection completes before any unlink, and every unlink rechecks the
            // directory plus entry identity. File.delete never traverses a symlink.
            for ((file, proof) in identities) {
                check(current() && identity(file) == proof && file.delete())
            }
            check(current())
            work.delete()
        }
    }

    private data class Identity(val kind: Char, val inode: String)
    private fun identity(file: File): Identity =
        if (System.getProperty("java.vm.name").orEmpty().equals("Dalvik", true)) {
            val stat = Os.lstat(file.absolutePath)
            val kind = when {
                OsConstants.S_ISDIR(stat.st_mode) -> 'd'
                OsConstants.S_ISREG(stat.st_mode) -> 'f'
                OsConstants.S_ISLNK(stat.st_mode) -> 'l'
                else -> '?'
            }
            Identity(kind, "${stat.st_dev}:${stat.st_ino}")
        } else JvmCommercialWorkspace.identity(file).let { Identity(it.first, it.second) }
}

/** Lazy host-only inode adapter; every supported Android API uses lstat above. */
@android.annotation.SuppressLint("NewApi")
private object JvmCommercialWorkspace {
    fun identity(file: File): Pair<Char, String> {
        val attr = java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        val kind = when { attr.isDirectory -> 'd'; attr.isRegularFile -> 'f'; attr.isSymbolicLink -> 'l'; else -> '?' }
        return kind to checkNotNull(attr.fileKey()).toString()
    }
}
