package ai.skydive.agent.brain

/**
 * Sideload developer flavor loads the verified read-only Google Maven liblitertlm_jni.so extract.
 */
internal object NativeRuntimeLoader {
    fun loadDownloaded(path: String) {
        System.load(path)
    }
}
