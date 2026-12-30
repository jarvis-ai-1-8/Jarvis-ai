package ai.skydive.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ai.skydive.agent.core.AgentPrefs

/**
 * Silently restarts the persistent local Skydive MCP server after phone reboot or app update
 * once the user has completed one-time setup — so AntiGem reconnects automatically with zero taps.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        ai.skydive.agent.core.JarvisPolicy.wake(context)
        val shouldAutoStart = AgentPrefs.isMcpPairedOnce(context) || AgentPrefs.isSetupComplete(context)
        if (!shouldAutoStart) return

        // Guarded so Android 15+ background FGS restrictions never crash on boot
        runCatching {
            McpService.start(context.applicationContext)
        }
    }
}
