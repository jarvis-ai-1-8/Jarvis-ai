package ai.skydive.agent.brain

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * In-Process On-Device AI Brain Engine powered by Google AI Edge LiteRT-LM 0.19.0
 * (aligned with AntiGem's `LocalLlmEngine.kt` + Android 14+ W^X read-only native loading).
 *
 * Production JNI Safety Hardening:
 * - Guards active JNI `Conversation` access (`cancelProcess` vs `close`) under `convLock`
 *   and awaits native worker drain (`done.await(300ms)`) before closing to prevent JNI SIGSEGV.
 * - Uses isolated transient `Conversation` instances when `reuseConversation == false` so
 *   one-shot screen observations never evict the warm conversational KV cache.
 */
object OnDeviceLiteRtBrain {

    private const val TAG = "OnDeviceLiteRtBrain"
    private const val IDLE_UNLOAD_MS = 10 * 60_000L

    data class EngineState(
        val loadedModel: String? = null,
        val activeBackend: String? = null,
        val loading: String? = null,
        val error: String? = null,
        val lastTtftMs: Long = 0L,
        val lastTotalMs: Long = 0L,
        val loadMs: Long = 0L
    )

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private class LoadedHandle(
        val engine: Engine,
        val modelPath: String,
        val modelId: String,
        val backendPref: String,
        val backendUsed: String,
        val maxContext: Int,
        var conversation: Conversation? = null,
        var conversationKey: String = "",
        var turnsInConversation: Int = 0
    )

    private val lock = ReentrantLock()
    private val convLock = Any()
    private val closedConversations = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Conversation, Boolean>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var runtimeLoadedPath: String? = null
    @Volatile private var loaded: LoadedHandle? = null
    @Volatile private var activeRunningConversation: Conversation? = null
    @Volatile private var activeTurnCancelled: AtomicBoolean? = null
    @Volatile private var stopLoading = false

    private var idleJob: Job? = null

    internal fun shouldUseBundledRuntime(): Boolean =
        !ai.skydive.agent.BuildConfig.ALLOW_DYNAMIC_SO_DOWNLOAD

    private fun ensureRuntimeLoaded(runtimePath: String?) {
        if (runtimeLoadedPath != null) return
        if (LocalModelManager.supportedAbi() == null) {
            val msg = "On-device AI requires a 64-bit device; using Cloud AI instead."
            _state.value = EngineState(error = msg)
            throw UnsupportedOperationException(msg)
        }
        if (shouldUseBundledRuntime()) {
            try {
                System.loadLibrary("litertlm_jni")
                runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }
                runtimeLoadedPath = "bundled:litertlm_jni"
                return
            } catch (e: Throwable) {
                val msg = "Bundled native engine load failed (${e.javaClass.simpleName}): ${e.message?.take(180) ?: "unknown"}"
                Log.e(TAG, msg, e)
                _state.value = EngineState(error = msg)
                throw IllegalStateException(msg, e)
            }
        }
        try {
            check(!android.os.Looper.getMainLooper().isCurrentThread) { "Runtime loading requires a worker thread." }
            val f = File(requireNotNull(runtimePath))
            val abi = requireNotNull(LocalModelManager.supportedAbi())
            check(java.nio.file.Files.isRegularFile(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "Runtime is missing. Reinstall the engine."
            }
            check(f.setExecutable(true, true) && f.setReadOnly()) { "Could not protect installed runtime." }
            if (!RuntimeIntegrity.verify(f, abi)) {
                // A same-sized replacement must never be reused on a subsequent attempt.
                f.delete()
                LocalModelManager.invalidateStatusCache()
                error("Runtime integrity check failed. Reinstall the engine.")
            }
            NativeRuntimeLoader.loadDownloaded(f.absolutePath)
            runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }
            runtimeLoadedPath = f.absolutePath
        } catch (e: Throwable) {
            val msg = "Native engine load failed (${e.javaClass.simpleName}): ${e.message?.take(180) ?: "unknown"}"
            Log.e(TAG, msg, e)
            _state.value = EngineState(error = msg)
            throw IllegalStateException(msg, e)
        }
    }

    private fun engineForLocked(
        context: Context,
        spec: LocalModelSpec,
        modelFile: File,
        runtimeFile: File?,
        backendPref: String
    ): LoadedHandle {
        loaded?.let { cur ->
            if (cur.modelPath == modelFile.absolutePath && cur.backendPref == backendPref) {
                return cur
            }
        }
        unloadLocked()
        _state.value = EngineState(loading = spec.displayName)
        stopLoading = false
        ensureRuntimeLoaded(runtimeFile?.absolutePath)
        val gpuCachePath = LocalModelManager.cacheDir(context).absolutePath

        fun create(targetBackend: String, cacheDir: String?, maxTokens: Int): Engine {
            val cfg = EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = if (targetBackend == "cpu") Backend.CPU() else Backend.GPU(),
                visionBackend = null,
                maxNumTokens = maxTokens,
                cacheDir = cacheDir
            )
            val engine = Engine(cfg)
            // Per LiteRT-LM Kotlin contract: do NOT call engine.close() if initialize() throws!
            engine.initialize()
            if (stopLoading) {
                runCatching { engine.close() }
                _state.value = EngineState()
                throw java.util.concurrent.CancellationException("Loading stopped")
            }
            return engine
        }

        val startMs = System.currentTimeMillis()
        val fastCtx = minOf(spec.maxContext, 768)
        val attempts = buildList {
            if (backendPref == "gpu") {
                add(Triple("gpu", gpuCachePath, fastCtx))
                add(Triple("gpu", null, fastCtx))
                if (spec.maxContext != fastCtx) add(Triple("gpu", null, spec.maxContext))
            }
            add(Triple("cpu", null, fastCtx))
            if (spec.maxContext != fastCtx) add(Triple("cpu", null, spec.maxContext))
        }

        var engine: Engine? = null
        var usedBackend = backendPref
        var lastError: Throwable? = null
        // Avoid repeating failed driver initializations on every cold start.
        val prefs = context.getSharedPreferences("litert_startup", Context.MODE_PRIVATE)
        val key = listOf(spec.id, backendPref, android.os.Build.FINGERPRINT,
            modelFile.lastModified(), runtimeFile?.lastModified(), context.packageManager
                .getPackageInfo(context.packageName, 0).lastUpdateTime).joinToString("|")
        val best = prefs.getInt(key, -1)
        var actualContext = fastCtx
        for (idx in FastRoute.attemptOrder(attempts.size, best)) {
            val attempt = attempts[idx]
            val (bk, cDir, ctxLimit) = attempt
            try {
                engine = create(bk, cDir, ctxLimit)
                actualContext = ctxLimit
                usedBackend = bk
                if (best != idx) prefs.edit().putInt(key, idx).apply()
                break
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                Log.w(TAG, "Init attempt #${idx + 1} failed ($bk, cache=${cDir != null}, ctx=$ctxLimit): ${e.message}", e)
                if (cDir != null) {
                    LocalModelManager.clearCacheDir(context)
                }
            }
        }
        val readyEngine = engine ?: run {
            val msg = "Model load failed (${lastError?.javaClass?.simpleName ?: "Error"}): ${lastError?.message?.take(220) ?: "Try Qwen 3 · 0.6B Fast or CPU mode."}"
            _state.value = EngineState(error = msg)
            throw IllegalStateException(msg, lastError)
        }
        Log.i(TAG, "Loaded ${spec.id} on $usedBackend in ${System.currentTimeMillis() - startMs} ms")
        return LoadedHandle(
            engine = readyEngine,
            modelPath = modelFile.absolutePath,
            modelId = spec.id,
            backendPref = backendPref,
            backendUsed = usedBackend,
            maxContext = actualContext
        ).also {
            loaded = it
            _state.value = EngineState(loadedModel = spec.displayName, activeBackend = usedBackend, loadMs = System.currentTimeMillis()-startMs)
        }
    }

    private fun safeCloseConversation(conv: Conversation?) {
        if (conv == null) return
        synchronized(convLock) {
            if (activeRunningConversation === conv) {
                activeRunningConversation = null
            }
            // Enforce close-once semantics per LiteRT-LM Kotlin contract
            if (closedConversations.add(conv)) {
                runCatching { conv.close() }
            }
        }
    }

    private fun unloadLocked() {
        val h = loaded ?: return
        loaded = null
        safeCloseConversation(h.conversation)
        h.conversation = null
        runCatching { h.engine.close() }
        _state.value = EngineState()
    }

    fun unload() {
        if (_state.value.loading != null) stopLoading = true
        cancel()
        scope.launch {
            lock.withLock { unloadLocked() }
        }
    }

    fun isLoading(): Boolean = _state.value.loading != null

    /**
     * Thread-safe JNI cancellation: synchronizes on [convLock] so `cancelProcess()` never races
     * against a concurrent `Conversation.close()` call on the worker thread.
     */
    fun cancel() {
        // A startup warm-up has no active turn. Let it finish when the next utterance arrives.
        if (activeTurnCancelled != null && _state.value.loading != null) stopLoading = true
        activeTurnCancelled?.set(true)
        synchronized(convLock) {
            val active = activeRunningConversation
            if (active != null) {
                runCatching { active.cancelProcess() }
            }
        }
    }

    fun prepareOffline(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (ai.skydive.agent.core.JarvisPolicy.sleeping || isLoading()) return@launch
            val spec = LocalModelManager.activeReadyModel(app) ?: return@launch
            warmUp(app, spec, ai.skydive.agent.core.AgentPrefs.getOnDeviceBackend(app))
        }
    }

    fun warmUp(context: Context, spec: LocalModelSpec, backendPref: String) {
        if (LocalModelManager.supportedAbi() == null) return
        val modelFile = LocalModelManager.getModelFile(context, spec)
        if (!modelFile.isFile || !LocalModelManager.isRuntimeInstalled(context)) return
        val runtimeFile = if (shouldUseBundledRuntime()) null else LocalModelManager.runtimeFile(context)
        scope.launch {
            runCatching {
                lock.withLock {
                    engineForLocked(context, spec, modelFile, runtimeFile, backendPref)
                }
            }.onFailure {
                Log.w(TAG, "Warm-up failed", it)
            }
            scheduleIdleUnload()
        }
    }

    private fun scheduleIdleUnload() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            if (lock.tryLock()) {
                try {
                    unloadLocked()
                } finally {
                    lock.unlock()
                }
            }
        }
    }

    fun streamGenerate(
        context: Context,
        spec: LocalModelSpec,
        backendPref: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 110,
        reuseConversation: Boolean = true,
        firstTokenTimeoutMs: Long = 4_500L,
        totalTimeoutMs: Long = 10_000L,
        isCurrent: () -> Boolean = { true },
        onDelta: (String) -> Unit
    ): Boolean {
        val requestStartMs = android.os.SystemClock.elapsedRealtime()
        if (LocalModelManager.supportedAbi() == null) return false
        val modelFile = LocalModelManager.getModelFile(context, spec)
        if (!modelFile.isFile || !LocalModelManager.isRuntimeInstalled(context)) return false
        val runtimeFile = if (shouldUseBundledRuntime()) null else LocalModelManager.runtimeFile(context)

        val deadline = requestStartMs + if (isLoading()) 12000L else 350L
        while (isCurrent() && android.os.SystemClock.elapsedRealtime() < deadline) {
            if (lock.tryLock(50L, TimeUnit.MILLISECONDS)) break
        }
        if (!lock.isHeldByCurrentThread) {
            Log.w(TAG, "LiteRT-LM busy loading/generating; skipping wait")
            return false
        }
        try {
            if (!isCurrent()) return false
            idleJob?.cancel()
            var transientConv: Conversation? = null
            val cancelledFlag = AtomicBoolean(false)
            activeTurnCancelled = cancelledFlag
            try {
                val handle = engineForLocked(context, spec, modelFile, runtimeFile, backendPref)
                if (!isCurrent() || cancelledFlag.get()) return false
                val key = "${spec.id}|${systemPrompt.hashCode()}"

                val conv: Conversation = if (!reuseConversation) {
                    // Use an isolated transient conversation so we don't evict the warm multi-turn KV cache!
                    handle.engine.createConversation(
                        ConversationConfig(
                            systemInstruction = systemPrompt.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                            samplerConfig = SamplerConfig(
                                topK = spec.topK,
                                topP = spec.topP,
                                temperature = spec.temperature
                            )
                        )
                    ).also { transientConv = it }
                } else if (handle.conversation != null && handle.conversationKey == key && handle.turnsInConversation < 6) {
                    handle.turnsInConversation++
                    handle.conversation!!
                } else {
                    safeCloseConversation(handle.conversation)
                    handle.engine.createConversation(
                        ConversationConfig(
                            systemInstruction = systemPrompt.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                            samplerConfig = SamplerConfig(
                                topK = spec.topK,
                                topP = spec.topP,
                                temperature = spec.temperature
                            )
                        )
                    ).also {
                        handle.conversation = it
                        handle.conversationKey = key
                        handle.turnsInConversation = 1
                    }
                }

                synchronized(convLock) {
                    activeRunningConversation = conv
                }

                val done = CountDownLatch(1)
                val firstTokLatch = CountDownLatch(1)
                val genStartMs = android.os.SystemClock.elapsedRealtime()
                val firstTokenMs = java.util.concurrent.atomic.AtomicLong(0L)
                val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
                val emittedAny = AtomicBoolean(false)

                conv.sendMessageAsync(
                    Message.user(userPrompt),
                    object : MessageCallback {
                        override fun onMessage(message: Message) {
                            if (cancelledFlag.get()) return
                            val delta = message.contents.contents
                                .filterIsInstance<Content.Text>()
                                .joinToString("") { it.text }
                            if (delta.isNotEmpty() && !cancelledFlag.get()) {
                                if (firstTokenMs.compareAndSet(0L, android.os.SystemClock.elapsedRealtime())) {
                                    firstTokLatch.countDown()
                                }
                                emittedAny.set(true)
                                onDelta(delta)
                            }
                        }

                        override fun onDone() {
                            firstTokLatch.countDown()
                            done.countDown()
                        }

                        override fun onError(throwable: Throwable) {
                            failure.set(throwable)
                            firstTokLatch.countDown()
                            done.countDown()
                        }
                    },
                    mapOf("enable_thinking" to false),
                    maxOutputToken = maxTokens.coerceIn(48, 512)
                )

                val gotFirst = firstTokLatch.await(firstTokenTimeoutMs, TimeUnit.MILLISECONDS)
                if (!gotFirst && !emittedAny.get()) {
                    cancelledFlag.set(true)
                    Log.w(TAG, "First-token timeout (${firstTokenTimeoutMs}ms) — cancelling local turn")
                    synchronized(convLock) { runCatching { conv.cancelProcess() } }
                    done.await(300L, TimeUnit.MILLISECONDS)
                    if (conv === handle.conversation) {
                        safeCloseConversation(conv)
                        handle.conversation = null
                    }
                    _state.value = _state.value.copy(
                        error = "Timed out waiting for first token (try Qwen 3 · 0.6B Fast or CPU mode)."
                    )
                    return false
                }

                val remainingMs = (totalTimeoutMs - (android.os.SystemClock.elapsedRealtime() - genStartMs)).coerceAtLeast(1_500L)
                val finished = done.await(remainingMs, TimeUnit.MILLISECONDS)
                if (!finished || cancelledFlag.get()) {
                    cancelledFlag.set(true)
                    synchronized(convLock) { runCatching { conv.cancelProcess() } }
                    done.await(300L, TimeUnit.MILLISECONDS)
                    if (conv === handle.conversation) {
                        safeCloseConversation(conv)
                        handle.conversation = null
                    }
                }
                val ftMs = firstTokenMs.get()
                if (ftMs > 0L) {
                    _state.value = _state.value.copy(
                        lastTtftMs = (ftMs-requestStartMs).coerceAtLeast(1L),
                        lastTotalMs = (android.os.SystemClock.elapsedRealtime()-requestStartMs).coerceAtLeast(1L)
                    )
                }
                val err = failure.get()
                if (err != null) {
                    Log.w(TAG, "LiteRT-LM generation error", err)
                    if (conv === handle.conversation) {
                        safeCloseConversation(conv)
                        handle.conversation = null
                    }
                    return emittedAny.get() && !cancelledFlag.get()
                }
                return emittedAny.get() && !cancelledFlag.get()
            } catch (e: Throwable) {
                Log.w(TAG, "On-device LiteRT-LM failed", e)
                _state.value = _state.value.copy(error = e.message?.take(260) ?: e.javaClass.simpleName)
                return false
            } finally {
                activeTurnCancelled = null
                synchronized(convLock) {
                    activeRunningConversation = null
                }
                safeCloseConversation(transientConv)
                scheduleIdleUnload()
            }
        } finally {
            lock.unlock()
        }
    }
}
