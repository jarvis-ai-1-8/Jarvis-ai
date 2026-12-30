package ai.skydive.agent.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import ai.skydive.agent.core.JarvisPolicy

data class NotificationSnapshot(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAtMs: Long,
    val isClearable: Boolean,
    val canDirectReply: Boolean = false
)

data class NotificationReplyResult(
    val ok: Boolean,
    val appLabel: String,
    val sender: String,
    val detail: String
)

/**
 * Optional NotificationListenerService allowing Skydive & AntiGem MCP to read, count,
 * and summarize active phone notifications without pulling down the notification shade.
 */
class SkydiveNotificationService : NotificationListenerService() {

    companion object {
        private const val MAX_BUFFERED = 40

        @Volatile
        var instance: SkydiveNotificationService? = null
            private set

        // Read active notifications on demand. Never retain cleared conversations or
        // process every notification while the assistant is asleep.
        private fun unavailable(context: Context): Boolean =
            JarvisPolicy.asleep(context) || context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked

        private val TRACKED_SOCIAL_PACKAGES: Map<String, String> = mapOf(
            "com.whatsapp" to "whatsapp",
            "com.whatsapp.w4b" to "whatsapp_business",
            "com.instagram.android" to "instagram",
            "com.zhiliaoapp.musically" to "tiktok",
            "com.ss.android.ugc.trill" to "tiktok",
            "com.google.android.gm" to "gmail",
            "com.facebook.orca" to "messenger",
            "com.facebook.mlite" to "messenger",
            "org.telegram.messenger" to "telegram"
        )

        /**
         * Returns a fast (<5 ms) snapshot of unread social & email notifications and reports available
         * RemoteInput direct-reply actions for instant background replies.
         */
        fun getSocialInboxSnapshot(): JsonArray {
            val svc = instance ?: return JsonArray(emptyList())
            if (unavailable(svc) || !AutomationSettings.isEnabled(svc.applicationContext, AutomationFeature.NOTIFICATION_REPLIES)) {
                return JsonArray(emptyList())
            }
            val active = runCatching { svc.activeNotifications ?: emptyArray() }.getOrDefault(emptyArray())
            return buildJsonArray {
                for (sbn in active) {
                    if (sbn.packageName == svc.packageName || sbn.isOngoing || ai.skydive.agent.core.JarvisPolicy.protected(svc, sbn.packageName)) continue
                    val appLabel = TRACKED_SOCIAL_PACKAGES[sbn.packageName] ?: sbn.packageName.substringAfterLast('.')
                    val extras = sbn.notification?.extras ?: continue
                    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                    val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                        ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                    if (title.isBlank() && text.isBlank()) continue

                    val replyAction = sbn.notification.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }


                    add(buildJsonObject {
                        put("key", sbn.key ?: "${sbn.packageName}_${sbn.postTime}")
                        put("app", appLabel)
                        put("sender_or_subject", title.take(100))
                        put("preview", text.take(180))
                        put("can_direct_reply", replyAction != null)
                    })
                }
            }
        }

        /**
         * Replies silently in the background via Android Notification RemoteInput (<20 ms) when available.
         */
        fun replyViaNotificationIfAvailable(appName: String, senderName: String, replyText: String): Boolean {
            return replyToNotification(appName, senderName, replyText).ok
        }

        fun replyToNotification(appName: String, senderName: String, replyText: String, expectedKey:String? = null, expectedTime:Long? = null, current:()->Boolean = { true }): NotificationReplyResult {
            val svc = instance ?: return NotificationReplyResult(
                false, appName, senderName,
                "Notification Reader is not enabled. Enable it in Permissions & Automation Studio."
            )
            if (unavailable(svc) || !AutomationSettings.isEnabled(svc.applicationContext, AutomationFeature.NOTIFICATION_REPLIES)) {
                return NotificationReplyResult(
                    false, appName, senderName,
                    "Notification Reading & Replies is turned off in Automation Studio."
                )
            }
            val appNeedle = appName.trim().lowercase(Locale.US)
            val senderNeedle = senderName.trim().lowercase(Locale.US)
            val cleanReply = replyText.trim()
            if (senderNeedle.isEmpty() || cleanReply.isEmpty()) {
                return NotificationReplyResult(false, appName, senderName, "Provide both sender name and reply message.")
            }

            val matches = runCatching { svc.activeNotifications.orEmpty().filter { sbn ->
                val label = TRACKED_SOCIAL_PACKAGES[sbn.packageName] ?: sbn.packageName
                val n = sbn.notification
                !sbn.isOngoing && sbn.packageName != svc.packageName &&
                    (appNeedle == label || appNeedle == sbn.packageName) &&
                    n.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
                    !ai.skydive.agent.core.JarvisPolicy.protected(svc,sbn.packageName) &&
                    n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.equals(senderNeedle,true) == true
            } }.getOrNull().orEmpty()
            val target = matches.singleOrNull()?.takeIf {
                expectedKey == null || (it.key == expectedKey && it.postTime == expectedTime)
            } ?: return NotificationReplyResult(false,appName,senderName,"Chat changed, expired or ambiguous. Please review the inbox again.")
            val action = target.notification.actions?.singleOrNull { a ->
                a.actionIntent?.creatorPackage == target.packageName &&
                    a.remoteInputs?.singleOrNull()?.allowFreeFormInput == true
            } ?: return NotificationReplyResult(false,appName,senderName,"No unique direct reply action for this chat.")
            if (svc.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
                ai.skydive.agent.core.JarvisPolicy.sleeping)
                return NotificationReplyResult(false,appName,senderName,"Unlock your phone and try again.")
            val remoteInputs = action.remoteInputs
                ?: return NotificationReplyResult(false, appName, senderName, "Notification doesn't support inline reply.")
            val sent = runCatching {
                val fillIntent = Intent()
                val bundle = Bundle()
                for (ri: RemoteInput in remoteInputs) {
                    bundle.putCharSequence(ri.resultKey, cleanReply)
                }
                RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
                if (!current() || unavailable(svc)) return@runCatching false
                action.actionIntent.send(svc.applicationContext, 0, fillIntent)
                true
            }.getOrDefault(false)
            return NotificationReplyResult(
                ok = sent,
                appLabel = appNeedle,
                sender = senderName,
                detail = if (sent) "Reply for $senderName passed to the app. Delivery is unconfirmed." else "Couldn't send inline reply."
            )
        }

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context, SkydiveNotificationService::class.java).flattenToString()
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            return flat.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun openSettings(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun getActiveSnapshots(context: Context, limit: Int = 15, appFilter: String? = null): List<NotificationSnapshot> {
            if (unavailable(context) || !AutomationSettings.isEnabled(context, AutomationFeature.NOTIFICATION_REPLIES)) {
                return emptyList()
            }
            val capped = limit.coerceIn(1, MAX_BUFFERED)
            val svc = instance
            val liveList = if (svc != null) {
                runCatching {
                    svc.activeNotifications
                        ?.filter { sbn -> sbn.packageName != context.packageName && !sbn.isOngoing && !ai.skydive.agent.core.JarvisPolicy.protected(context, sbn.packageName) }
                        ?.mapNotNull { sbn -> svc.toSnapshot(sbn) }
                        ?.sortedByDescending { it.postedAtMs }
                }.getOrNull()
            } else null

            val source = liveList ?: emptyList()
            val needle = appFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            return source
                .filter { snap ->
                    needle == null ||
                        snap.appLabel.lowercase().contains(needle) ||
                        snap.packageName.lowercase().contains(needle) ||
                        snap.title.lowercase().contains(needle)
                }
                .take(capped)
        }

        fun dismissSingleNotification(key: String): Boolean {
            val svc = instance ?: return false
            if (unavailable(svc) || !AutomationSettings.isEnabled(svc.applicationContext, AutomationFeature.NOTIFICATION_REPLIES)) {
                return false
            }
            val ok = runCatching { svc.cancelNotification(key); true }.getOrDefault(false)
            return ok
        }

        fun dismissAllClearable(): Int {
            val svc = instance ?: return 0
            if (unavailable(svc) || !AutomationSettings.isEnabled(svc.applicationContext, AutomationFeature.NOTIFICATION_REPLIES)) {
                return 0
            }
            val count = runCatching {
                val clearable = svc.activeNotifications?.count { it.isClearable } ?: 0
                svc.cancelAllNotifications()
                clearable
            }.getOrDefault(0)
            return count
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        if (!JarvisPolicy.asleep(this)) McpState.appendLog("Notification Reader ready")
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun toSnapshot(sbn: StatusBarNotification): NotificationSnapshot? {
        val extras = sbn.notification?.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val smallText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val body = bigText.ifBlank { smallText }.take(240)
        if (title.isEmpty() && body.isEmpty()) return null

        val pkg = sbn.packageName.orEmpty()
        val appLabel = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        val replyAction = sbn.notification.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }


        return NotificationSnapshot(
            key = sbn.key ?: "${pkg}_${sbn.postTime}",
            packageName = pkg,
            appLabel = appLabel,
            title = title.take(100),
            text = body,
            postedAtMs = sbn.postTime,
            isClearable = sbn.isClearable,
            canDirectReply = replyAction != null
        )
    }
}
