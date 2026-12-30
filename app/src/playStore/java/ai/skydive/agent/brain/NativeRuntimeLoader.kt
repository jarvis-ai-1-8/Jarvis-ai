package ai.skydive.agent.brain

/**
 * Play Store flavor bundles 16 KB-aligned liblitertlm_jni.so directly inside the AAB
 * and loads it via System.loadLibrary("litertlm_jni") — never dynamic path loading.
 */
internal object NativeRuntimeLoader {
    fun loadDownloaded(path: String) {
        throw UnsupportedOperationException("Dynamic runtime loading is disabled in the Play Store flavor: $path")
    }
}
