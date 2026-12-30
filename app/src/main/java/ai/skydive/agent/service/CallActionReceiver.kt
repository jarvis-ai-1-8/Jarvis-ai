package ai.skydive.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ai.skydive.agent.voice.VoiceAssistantEngine

/** Only immutable, app-owned PiP actions can reach this private receiver. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (ai.skydive.agent.core.JarvisPolicy.asleep(context)) return
        if (!McpState.isInLiveCall.value) return
        val engine = VoiceAssistantEngine.getShared(context.applicationContext).second
        when (intent.action) {
            "ai.skydive.agent.MUTE" -> engine.toggleCallMute()
            "ai.skydive.agent.END" -> engine.endLiveCall()
        }
    }
}
