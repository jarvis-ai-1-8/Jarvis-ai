package ai.skydive.agent

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.brain.OnDeviceLiteRtBrain
import ai.skydive.agent.voice.VoiceAssistantEngine

/**
 * Process-scoped holder for [PhoneAgentBackend] and [VoiceAssistantEngine].
 * Keeps application-scoped instances off static companion fields (zero StaticFieldLeak),
 * installs a privacy-safe crash breadcrumb handler, and reclaims idle native LLM weights under memory pressure.
 */
class SkydiveApplication : Application() {
    private val sharedLock = Any()

    @Volatile
    private var backendInstance: PhoneAgentBackend? = null

    @Volatile
    private var engineInstance: VoiceAssistantEngine? = null

    override fun onCreate() {
        super.onCreate()
        ai.skydive.agent.core.JarvisPolicy.restore(this)
        installCrashBreadcrumbHandler()
    }

    private fun installCrashBreadcrumbHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val topFrame = throwable.stackTrace.firstOrNull()
                    ?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                    ?: "unknown"
                // Anonymized summary only (zero user prompts, transcripts, or API keys)
                val summary = "${throwable.javaClass.simpleName}@$topFrame@${System.currentTimeMillis()}"
                getSharedPreferences("deepdive_diag", Context.MODE_PRIVATE)
                    .edit()
                    .putString("last_crash_meta", summary)
                    .commit()
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            // Reclaim idle GPU/CPU LiteRT-LM weights cleanly so low-RAM devices avoid OOM kills
            if (!OnDeviceLiteRtBrain.isLoading()) {
                runCatching { OnDeviceLiteRtBrain.unload() }
            }
        }
    }

    fun getOrCreateSharedVoice(): Pair<PhoneAgentBackend, VoiceAssistantEngine> {
        val existingB = backendInstance
        val existingE = engineInstance
        if (existingB != null && existingE != null) return existingB to existingE
        return synchronized(sharedLock) {
            val b = backendInstance ?: PhoneAgentBackend(this).also { backendInstance = it }
            val e = engineInstance ?: VoiceAssistantEngine(this, b).also { engineInstance = it }
            b to e
        }
    }

    fun endJarvisSession() {
        val voice = synchronized(sharedLock) {
            backendInstance = null
            engineInstance.also { engineInstance = null }
        }
        runCatching { voice?.endLiveCall() }
        runCatching { voice?.destroy() }
    }

    fun clearSharedEngineIfSame(target: VoiceAssistantEngine) {
        synchronized(sharedLock) {
            if (engineInstance === target) {
                engineInstance = null
            }
        }
    }
}
