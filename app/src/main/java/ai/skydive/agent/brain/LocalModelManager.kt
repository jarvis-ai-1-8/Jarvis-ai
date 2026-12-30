package ai.skydive.agent.brain

import android.content.Context
import android.os.Build
import ai.skydive.agent.core.AgentPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/** Pinned uncompressed jni/<ABI>/liblitertlm_jni.so in Google's litertlm-android 0.19.0 AAR.
 * A runtime upgrade must explicitly update both ABI pins. Presence checks never authorize execution.
 */
internal object RuntimeIntegrity {
    data class Pin(val size: Long, val sha256: String)

    fun pin(abi: String): Pin? = when (abi) {
        "arm64-v8a" -> Pin(22_692_856L, "b90d81bcd8516bce234f7e8b3e256a0c1c7dab193dc2b313fc55b78a627b1f06")
        "x86_64" -> Pin(26_847_200L, "c61855cd7f68e0015328e71d18bb181edf2ef675f1f51175ff5e050bcb603486")
        else -> null
    }

    fun verify(file: File, abi: String): Boolean {
        if (LocalModelManager.RUNTIME_VERSION != "0.19.0") return false
        return matches(file, pin(abi) ?: return false)
    }

    fun matches(file: File, pin: Pin): Boolean {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() != pin.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > pin.size) return false
                digest.update(buffer, 0, n)
            }
            if (total != pin.size) return false
        }
        return java.math.BigInteger(1, digest.digest()).toString(16).padStart(64, '0') == pin.sha256
    }
}

data class LocalModelSpec(
    val id: String,
    val family: String,
    val displayName: String,
    val sizeBytes: Long,
    val sizeLabel: String,
    val minRamGb: Int,
    val maxContext: Int,
    val topK: Int,
    val topP: Double,
    val temperature: Double,
    val description: String,
    val fileName: String,
    val downloadUrl: String,
    val ollamaTag: String
)

data class ModelDownloadState(
    val activeModelId: String? = null,
    val bytesDone: Long = 0L,
    val totalBytes: Long = 0L,
    val error: String? = null,
    val statusText: String? = null
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesDone.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

sealed class OnDeviceReadiness {
    data class Ready(val spec: LocalModelSpec) : OnDeviceReadiness()
    data class MissingRuntime(val downloadedSpec: LocalModelSpec) : OnDeviceReadiness()
    data object MissingModel : OnDeviceReadiness()
    data object Disabled : OnDeviceReadiness()
}

/**
 * On-Device AI Manager (Google AI Edge LiteRT-LM 0.19.0).
 *
 * Hardened with:
 * - Atomic single-flight download guard (`downloadInFlight`).
 * - Synchronized status snapshot cache (`statusLock`).
 * - Strict HTTPS redirect domain verification and `.part` file byte-completeness validation
 *   (`>= 98%` of `expectedBytes`) so truncated network drops never masquerade as valid models.
 */
object LocalModelManager {

    const val RUNTIME_VERSION = "0.19.0"
    const val RUNTIME_ID = "runtime"
    private const val RUNTIME_LIB_NAME = "liblitertlm_jni.so"
    private const val RUNTIME_AAR_SIZE_BYTES = 21_197_249L
    private const val MAX_RUNTIME_LIB_BYTES = 64L * 1024L * 1024L

    const val RUNTIME_AAR_URL =
        "https://dl.google.com/android/maven2/com/google/ai/edge/litertlm/litertlm-android/$RUNTIME_VERSION/litertlm-android-$RUNTIME_VERSION.aar"

    private val ALLOWED_REDIRECT_HOST_SUFFIXES = listOf(
        "huggingface.co",
        "hf.co",
        "xethub.hf.co",
        "cloudfront.net",
        "amazonaws.com",
        "google.com",
        "googleapis.com",
        "gvt1.com"
    )

    val CATALOG: List<LocalModelSpec> = listOf(
        LocalModelSpec(
            id = "qwen3-0.6b-lite",
            family = "Qwen",
            displayName = "Qwen 3 · 0.6B Fast",
            sizeBytes = 343_490_560L,
            sizeLabel = "328 MB",
            minRamGb = 4,
            maxContext = 4096,
            topK = 24,
            topP = 0.90,
            temperature = 0.78,
            description = "Recommended for quick offline replies on phones with 4 GB of RAM or more.",
            fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            ollamaTag = "qwen3:0.6b"
        ),
        LocalModelSpec(
            id = "qwen3-0.6b",
            family = "Qwen",
            displayName = "Qwen 3 · 0.6B",
            sizeBytes = 613_722_264L,
            sizeLabel = "585 MB",
            minRamGb = 4,
            maxContext = 4096,
            topK = 20,
            topP = 0.85,
            temperature = 0.7,
            description = "Sharper Qwen 3 quality — great everyday offline assistant.",
            fileName = "Qwen3-0.6B.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
            ollamaTag = "qwen3:0.6b"
        ),
        LocalModelSpec(
            id = "qwen2.5-1.5b",
            family = "Qwen",
            displayName = "Qwen 2.5 · 1.5B",
            sizeBytes = 1_597_922_856L,
            sizeLabel = "1.49 GB",
            minRamGb = 6,
            maxContext = 4096,
            topK = 20,
            topP = 0.8,
            temperature = 0.7,
            description = "AntiGem's compact Qwen pick — smarter Hinglish & tool reasoning.",
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/5e6e7a58d03777898b31330a15d2e0a5a9107de3/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            ollamaTag = "qwen2.5:1.5b"
        ),
        LocalModelSpec(
            id = "gemma-4-e2b",
            family = "Gemma",
            displayName = "Gemma 4 · E2B",
            sizeBytes = 2_588_147_712L,
            sizeLabel = "2.41 GB",
            minRamGb = 8,
            maxContext = 8192,
            topK = 64,
            topP = 0.95,
            temperature = 0.8,
            description = "Google's Gemma 4 (from AntiGem) — warm, deeply natural replies (8 GB RAM).",
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm",
            ollamaTag = "gemma3:1b"
        )
    )

    private val _downloadState = MutableStateFlow(ModelDownloadState())
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    private val statusLock = Any()
    private val cancelRequested = AtomicBoolean(false)
    private val downloadInFlight = AtomicBoolean(false)

    @Volatile private var cacheInit = false
    @Volatile private var cachedRuntimeOk = false
    @Volatile private var cachedRuntimePath = ""
    @Volatile private var cachedActiveModel: LocalModelSpec? = null
    @Volatile private var cachedReadiness: OnDeviceReadiness = OnDeviceReadiness.MissingModel
    private val cachedDownloadedIds = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun invalidateStatusCache(context: Context? = null) {
        synchronized(statusLock) {
            cacheInit = false
            cachedDownloadedIds.clear()
            if (context != null) refreshStatusCacheLocked(context)
        }
    }

    private fun ensureCacheInitialized(context: Context) {
        if (cacheInit) return
        synchronized(statusLock) {
            if (!cacheInit) refreshStatusCacheLocked(context)
        }
    }

    private fun refreshStatusCacheLocked(context: Context) {
        val abi = supportedAbi() ?: "arm64-v8a"
        val rt = File(File(context.applicationContext.filesDir, "litertlm"), "runtime/$RUNTIME_VERSION/$abi/$RUNTIME_LIB_NAME")
        cachedRuntimePath = rt.absolutePath
        // Fast availability hint only. Hash downloaded code on the loader worker before execution.
        cachedRuntimeOk = supportedAbi() != null && (!ai.skydive.agent.BuildConfig.ALLOW_DYNAMIC_SO_DOWNLOAD ||
            (rt.isFile && rt.length() == RuntimeIntegrity.pin(abi)?.size))

        var firstDownloaded: LocalModelSpec? = null
        val chosenId = AgentPrefs.getOnDeviceModelId(context)
        var chosenSpec: LocalModelSpec? = null
        for (spec in CATALOG) {
            val f = File(File(File(context.applicationContext.filesDir, "litertlm"), "models/${spec.id}"), spec.fileName)
            val ok = f.isFile && f.length() >= (spec.sizeBytes * 98L) / 100L
            cachedDownloadedIds[spec.id] = ok
            if (ok && firstDownloaded == null) firstDownloaded = spec
            if (ok && spec.id == chosenId) chosenSpec = spec
        }
        val selected = chosenSpec ?: firstDownloaded
        val enabled = AgentPrefs.isOnDeviceBrainEnabled(context)
        cachedActiveModel = if (enabled && cachedRuntimeOk) selected else null
        cachedReadiness = when {
            !enabled -> OnDeviceReadiness.Disabled
            selected == null -> OnDeviceReadiness.MissingModel
            cachedRuntimeOk -> OnDeviceReadiness.Ready(selected)
            else -> OnDeviceReadiness.MissingRuntime(selected)
        }
        cacheInit = true
    }

    fun supportedAbi(): String? {
        val abis = Build.SUPPORTED_ABIS ?: return null
        return when {
            abis.contains("arm64-v8a") -> "arm64-v8a"
            abis.contains("x86_64") -> "x86_64"
            else -> null
        }
    }

    private fun rootDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "litertlm")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun runtimeFile(context: Context): File {
        val abi = supportedAbi() ?: "arm64-v8a"
        val dir = File(rootDir(context), "runtime/$RUNTIME_VERSION/$abi")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, RUNTIME_LIB_NAME)
    }

    fun isRuntimeInstalled(context: Context): Boolean {
        if (!ai.skydive.agent.BuildConfig.ALLOW_DYNAMIC_SO_DOWNLOAD) {
            // Play Store flavor bundles liblitertlm_jni.so directly inside the AAB
            return true
        }
        ensureCacheInitialized(context)
        return cachedRuntimeOk
    }

    fun modelsDir(context: Context): File {
        val dir = File(rootDir(context), "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun cacheDir(context: Context): File {
        val dir = File(rootDir(context), "cache")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun clearCacheDir(context: Context) {
        runCatching { File(rootDir(context), "cache").deleteRecursively() }
    }

    fun getModelFile(context: Context, spec: LocalModelSpec): File {
        val dir = File(modelsDir(context), spec.id)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, spec.fileName)
    }

    fun isDownloaded(context: Context, spec: LocalModelSpec): Boolean {
        ensureCacheInitialized(context)
        return cachedDownloadedIds[spec.id] == true
    }

    fun findSpec(modelId: String): LocalModelSpec? =
        CATALOG.firstOrNull { it.id == modelId }

    fun activeReadyModel(context: Context): LocalModelSpec? {
        if (supportedAbi() == null) return null // LiteRT-LM 0.19.0 native binary is 64-bit only; 32-bit phones use Cloud AI cleanly
        ensureCacheInitialized(context)
        return cachedActiveModel
    }

    fun isOnDeviceBrainReady(context: Context): Boolean =
        activeReadyModel(context) != null

    fun readinessStatus(context: Context): OnDeviceReadiness {
        ensureCacheInitialized(context)
        return cachedReadiness
    }

    fun installRuntimeAndDownloadModel(context: Context, spec: LocalModelSpec): Boolean {
        if (!isRuntimeInstalled(context)) {
            val runtimeOk = installRuntime(context)
            if (!runtimeOk) return false
        }
        return downloadModel(context, spec)
    }

    fun deleteModel(context: Context, spec: LocalModelSpec): Boolean {
        if (_downloadState.value.activeModelId == spec.id) {
            cancelDownload()
        }
        if (OnDeviceLiteRtBrain.state.value.loadedModel == spec.displayName) {
            OnDeviceLiteRtBrain.unload()
        }
        val dir = File(modelsDir(context), spec.id)
        val ok = dir.deleteRecursively()
        if (AgentPrefs.getOnDeviceModelId(context) == spec.id) {
            AgentPrefs.setOnDeviceModelId(context, "")
        }
        invalidateStatusCache(context)
        return ok
    }

    fun deleteRuntime(context: Context): Boolean {
        if (_downloadState.value.activeModelId == RUNTIME_ID) {
            cancelDownload()
        }
        OnDeviceLiteRtBrain.unload()
        val ok = File(rootDir(context), "runtime").deleteRecursively()
        invalidateStatusCache(context)
        return ok
    }

    fun cancelDownload() {
        cancelRequested.set(true)
    }

    fun runCommandOllama(spec: LocalModelSpec): String =
        "pkg install -y ollama && (ollama serve &) && sleep 2 && ollama pull ${spec.ollamaTag}"

    fun formatSize(bytes: Long): String {
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.0f MB", mb)
        }
    }

    fun installRuntime(context: Context): Boolean {
        if (!ai.skydive.agent.BuildConfig.ALLOW_DYNAMIC_SO_DOWNLOAD) {
            return true
        }
        if (android.os.Looper.getMainLooper().isCurrentThread) {
            _downloadState.value = ModelDownloadState(error = "Install the runtime from a background worker.")
            return false
        }
        val abi = supportedAbi() ?: run {
            _downloadState.value = ModelDownloadState(
                error = "LiteRT-LM needs an arm64-v8a or x86_64 Android phone."
            )
            return false
        }
        if (!downloadInFlight.compareAndSet(false, true)) return false
        cancelRequested.set(false)

        val destFile = runtimeFile(context)
        val aarFile = File(destFile.parentFile, "litertlm-android-$RUNTIME_VERSION.aar")
        try {
            val downloaded = downloadFileWithResume(
                activeId = RUNTIME_ID,
                downloadUrl = RUNTIME_AAR_URL,
                destFile = aarFile,
                expectedBytes = RUNTIME_AAR_SIZE_BYTES,
                labelPrefix = "LiteRT-LM engine"
            )
            if (!downloaded) return false

            _downloadState.value = ModelDownloadState(
                activeModelId = RUNTIME_ID,
                bytesDone = RUNTIME_AAR_SIZE_BYTES,
                totalBytes = RUNTIME_AAR_SIZE_BYTES,
                statusText = "Extracting $abi runtime…"
            )

            val targetEntry = "jni/$abi/$RUNTIME_LIB_NAME"
            val tmpSo = try {
                File.createTempFile(RUNTIME_LIB_NAME, ".tmp", destFile.parentFile)
            } catch (_: java.io.IOException) {
                aarFile.delete()
                _downloadState.value = ModelDownloadState(error = "Could not create a runtime file. Check available storage.")
                return false
            }
            var extracted = false
            try {
                ZipInputStream(aarFile.inputStream().buffered()).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.name == targetEntry) {
                            var written = 0L
                            FileOutputStream(tmpSo).use { out ->
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    val r = zis.read(buf)
                                    if (r == -1) break
                                    written += r
                                    if (written > MAX_RUNTIME_LIB_BYTES) {
                                        throw IllegalStateException("Runtime library exceeds safety cap.")
                                    }
                                    out.write(buf, 0, r)
                                }
                            }
                            if (written < 15_000_000L) {
                                throw IllegalStateException("Extracted runtime appears incomplete.")
                            }
                            extracted = true
                            break
                        }
                        zis.closeEntry()
                    }
                }
                if (!extracted) {
                    throw IllegalStateException("No $abi runtime inside Google Maven AAR.")
                }
                check(tmpSo.setExecutable(true, true) && tmpSo.setReadOnly()) {
                    "Could not protect downloaded runtime."
                }
                check(RuntimeIntegrity.verify(tmpSo, abi)) {
                    "Runtime integrity check failed. Download the engine again."
                }
                // Same-directory atomic promotion keeps an existing runtime intact on failure.
                Files.move(tmpSo.toPath(), destFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                runCatching {
                    File(rootDir(context), "runtime").listFiles()?.forEach { verDir ->
                        if (verDir.name != RUNTIME_VERSION) verDir.deleteRecursively()
                    }
                }
                clearCacheDir(context)
                invalidateStatusCache(context)
                _downloadState.value = ModelDownloadState(statusText = "LiteRT-LM $RUNTIME_VERSION GPU engine ready!")
                return true
            } catch (e: Exception) {
                runCatching { tmpSo.delete() }
                _downloadState.value = ModelDownloadState(
                    error = e.message?.take(120) ?: "Couldn't extract LiteRT-LM runtime."
                )
                return false
            } finally {
                runCatching { aarFile.delete() }
            }
        } finally {
            downloadInFlight.set(false)
        }
    }

    fun downloadModel(context: Context, spec: LocalModelSpec): Boolean {
        if (!downloadInFlight.compareAndSet(false, true)) return false
        cancelRequested.set(false)

        return try {
            val finalFile = getModelFile(context, spec)
            val ok = downloadFileWithResume(
                activeId = spec.id,
                downloadUrl = spec.downloadUrl,
                destFile = finalFile,
                expectedBytes = spec.sizeBytes,
                labelPrefix = spec.displayName
            )
            if (ok) {
                AgentPrefs.setOnDeviceModelId(context, spec.id)
                AgentPrefs.setOnDeviceBrainEnabled(context, true)
                invalidateStatusCache(context)
                _downloadState.value = ModelDownloadState(statusText = "${spec.displayName} ready on-device!")
            }
            ok
        } finally {
            downloadInFlight.set(false)
        }
    }

    private fun resolveSafeRedirectUrl(baseUrl: String, locationHeader: String): String {
        val resolved = URI(baseUrl).resolve(locationHeader)
        val scheme = resolved.scheme?.lowercase(Locale.US).orEmpty()
        val host = resolved.host?.lowercase(Locale.US).orEmpty()
        if (scheme != "https") {
            throw SecurityException("Rejected insecure non-HTTPS redirect.")
        }
        val trusted = ALLOWED_REDIRECT_HOST_SUFFIXES.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
        if (!trusted) {
            throw SecurityException("Rejected untrusted redirect host: $host")
        }
        return resolved.toString()
    }

    private fun downloadFileWithResume(
        activeId: String,
        downloadUrl: String,
        destFile: File,
        expectedBytes: Long,
        labelPrefix: String,
        allowRetryReset: Boolean = true
    ): Boolean {
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        var existing = if (partFile.exists()) partFile.length() else 0L

        val freeBytes = runCatching { destFile.parentFile?.usableSpace ?: Long.MAX_VALUE }.getOrDefault(Long.MAX_VALUE)
        val neededBytes = (expectedBytes - existing).coerceAtLeast(0L) + 32L * 1024L * 1024L
        if (freeBytes < neededBytes) {
            _downloadState.value = ModelDownloadState(
                error = "Not enough storage for $labelPrefix — need ${formatSize(neededBytes)} free (${formatSize(freeBytes)} available)."
            )
            return false
        }

        _downloadState.value = ModelDownloadState(
            activeModelId = activeId,
            bytesDone = existing,
            totalBytes = expectedBytes,
            statusText = "Connecting for $labelPrefix…"
        )

        var conn: HttpURLConnection? = null
        return try {
            var currentUrl = downloadUrl
            var redirects = 0
            while (redirects < 6) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 12_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "JARVIS-AI/4.7 (Android)")
                    if (existing > 0L) {
                        setRequestProperty("Range", "bytes=$existing-")
                    }
                }
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location") ?: break
                    conn.disconnect()
                    currentUrl = resolveSafeRedirectUrl(currentUrl, loc)
                    redirects++
                    continue
                }
                if (code == 200) {
                    existing = 0L
                } else if (existing > 0L && (code == 416 || code == 403 || code == 400) && allowRetryReset) {
                    conn.disconnect()
                    runCatching { partFile.delete() }
                    return downloadFileWithResume(
                        activeId = activeId,
                        downloadUrl = downloadUrl,
                        destFile = destFile,
                        expectedBytes = expectedBytes,
                        labelPrefix = labelPrefix,
                        allowRetryReset = false
                    )
                } else if (code != 206) {
                    throw IllegalStateException("Download failed (HTTP $code) for $labelPrefix")
                }
                break
            }

            val activeConn = conn ?: throw IllegalStateException("No connection opened")
            val contentLen = activeConn.contentLengthLong
            val total = if (contentLen > 0L) existing + contentLen else expectedBytes
            var done = existing
            var lastPublishMs = 0L

            activeConn.inputStream.use { input ->
                FileOutputStream(partFile, existing > 0L).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (cancelRequested.get()) {
                            _downloadState.value = ModelDownloadState(statusText = "Paused — tap Download to resume.")
                            return false
                        }
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastPublishMs >= 160L) {
                            lastPublishMs = now
                            _downloadState.value = ModelDownloadState(
                                activeModelId = activeId,
                                bytesDone = done,
                                totalBytes = total,
                                statusText = "$labelPrefix: ${formatSize(done)} / ${formatSize(total)}"
                            )
                        }
                    }
                }
            }

            val minValidBytes = (expectedBytes * 98L) / 100L
            if (expectedBytes > 0L && partFile.length() < minValidBytes) {
                throw IllegalStateException("Incomplete download (${formatSize(partFile.length())} of ${formatSize(expectedBytes)}) — tap Download to resume.")
            }

            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                throw IllegalStateException("Couldn't finalize downloaded file.")
            }
            true
        } catch (e: Exception) {
            _downloadState.value = ModelDownloadState(
                error = e.message?.take(120) ?: "Download failed — check Wi-Fi and try again."
            )
            false
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
