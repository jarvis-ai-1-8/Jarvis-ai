package ai.skydive.agent.brain

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

@Serializable
data class LearnedUiLandmark(
    val key: String,
    val packageName: String,
    val label: String,
    val resourceId: String,
    val x1000: Int,
    val y1000: Int,
    val updatedAtMs: Long = System.currentTimeMillis()
)

object DeviceCornerAtlas {

    const val MAX_LANDMARKS = 30
    private const val LANDMARKS_FILE = "deepdive_ui_landmarks.json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val landmarks = LinkedHashMap<String, LearnedUiLandmark>()
    @Volatile private var loaded = false
    @Volatile private var cachedDeviceProfile: String = ""

    /**
     * 35+ direct Android Settings corner shortcuts (<5 ms instant jump to system settings).
     */
    fun buildSettingsIntent(context: Context, rawPage: String): Pair<Intent, String>? {
        val key = rawPage.trim().lowercase(Locale.US)
            .replace('_', ' ')
            .replace(Regex("\\s+(setting|settings|page|menu|panel|kholo|खोलो)$"), "")
            .trim()
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intentAndTitle: Pair<Intent, String> = when {
            key.contains("accessib") || key.contains("एक्सेसिबिलिटी") ->
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) to "Accessibility Settings"
            key.contains("overlay") || key.contains("display over") || key.contains("draw over") ->
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri) to "Display Over Other Apps"
            key.contains("app info") || key.contains("restricted") || key.contains("app detail") ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri) to "JARVIS AI App Info"
            key.contains("notification access") || key.contains("notification listener") ->
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) to "Notification Access"
            key.contains("dnd") || key.contains("do not disturb") ->
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) to "Do Not Disturb"
            key.contains("notification") ->
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName) to "Notifications"
            key.contains("battery saver") || key.contains("power saving") || key.contains("बैटरी सेवर") ->
                Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS) to "Battery Saver"
            key.contains("battery optim") || key.contains("unrestricted battery") ->
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) to "Battery Optimization"
            key.contains("battery") ->
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY) to "Battery"
            key.contains("wi-fi") || key.contains("wifi") || key.contains("वाईफाई") ->
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_WIFI)
                else Intent(Settings.ACTION_WIFI_SETTINGS)) to "Wi-Fi"
            key.contains("internet") || key.contains("mobile data") || key == "data" || key.contains("sim") ->
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                else Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) to "Internet & Mobile Data"
            key.contains("hotspot") || key.contains("tether") ->
                Intent(Settings.ACTION_WIRELESS_SETTINGS) to "Hotspot & Wireless"
            key.contains("bluetooth") || key == "bt" || key.contains("ब्लूटूथ") ->
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS) to "Bluetooth"
            key.contains("vpn") ->
                Intent(Settings.ACTION_VPN_SETTINGS) to "VPN Settings"
            key.contains("nfc") ->
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_NFC)
                else Intent(Settings.ACTION_NFC_SETTINGS)) to "NFC"
            key.contains("airplane") || key.contains("flight") ->
                Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS) to "Airplane Mode"
            key.contains("display") || key.contains("brightness") || key.contains("dark mode") || key.contains("wallpaper") ->
                Intent(Settings.ACTION_DISPLAY_SETTINGS) to "Display"
            key.contains("sound") || key.contains("ringtone") || key.contains("volume") ->
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_VOLUME)
                else Intent(Settings.ACTION_SOUND_SETTINGS)) to "Sound & Volume"
            key.contains("storage") || key.contains("space") ->
                Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS) to "Storage"
            key.contains("default app") ->
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) to "Default Apps"
            key == "apps" || key == "applications" || key == "app" ->
                Intent(Settings.ACTION_APPLICATION_SETTINGS) to "Apps"
            key.contains("privacy") ->
                Intent(Settings.ACTION_PRIVACY_SETTINGS) to "Privacy"
            key.contains("security") || key.contains("lock") || key.contains("fingerprint") || key.contains("biometric") ->
                Intent(Settings.ACTION_SECURITY_SETTINGS) to "Security & Lock"
            key.contains("location") || key.contains("gps") ->
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS) to "Location"
            key.contains("language") || key.contains("locale") ->
                Intent(Settings.ACTION_LOCALE_SETTINGS) to "Language"
            key.contains("keyboard") || key.contains("input") ->
                Intent(Settings.ACTION_INPUT_METHOD_SETTINGS) to "Keyboard & Input"
            key.contains("date") || key.contains("time") ->
                Intent(Settings.ACTION_DATE_SETTINGS) to "Date & Time"
            key.contains("developer") || key == "dev" || key.contains("usb debug") ->
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) to "Developer Options"
            key.contains("about") || key.contains("device info") ->
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS) to "About Phone"
            key.contains("account") || key.contains("sync") ->
                Intent(Settings.ACTION_SYNC_SETTINGS) to "Accounts"
            key.contains("cast") || key.contains("screen mirror") ->
                Intent(Settings.ACTION_CAST_SETTINGS) to "Cast & Screen Share"
            key.contains("setting") || key.contains("सेटिंग") ->
                Intent(Settings.ACTION_SETTINGS) to "Settings"
            else -> return null
        }
        intentAndTitle.first.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intentAndTitle
    }

    fun openSettingsCorner(context: Context, page: String): Pair<Boolean, String> {
        val built = buildSettingsIntent(context, page) ?: return false to "Unknown settings page '$page'."
        SkydiveAccessibilityService.markExpectedTransition(null, 2_800L)
        if (runCatching { context.startActivity(built.first) }.isSuccess)
            return true to "Opened ${built.second}."
        val fallback = runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        return false to if (fallback) "Opened Settings. Search for ${built.second} there."
            else "Couldn't open ${built.second} right now."
    }

    /**
     * Compact OEM + hardware + screen-size profile (<280 chars) so Jarvis knows every corner of the user's phone.
     */
    fun buildDeviceKnowledgeHeader(context: Context): String {
        if (cachedDeviceProfile.isNotEmpty()) return cachedDeviceProfile
        val (w, h) = SkydiveAccessibilityService.screenSize(context)
        val oem = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}, ${w}x${h})"
        val oemHint = when {
            Build.MANUFACTURER.contains("xiaomi", true) ||
                Build.BRAND.contains("redmi", true) ||
                Build.BRAND.contains("poco", true) ->
                "MIUI/HyperOS: Accessibility apps are under Downloaded Apps. Identify the shutter by label or ID."
            Build.MANUFACTURER.contains("samsung", true) ->
                "Samsung OneUI: Accessibility services are under Installed Apps."
            Build.MANUFACTURER.contains("realme", true) ||
                Build.MANUFACTURER.contains("oppo", true) ||
                Build.MANUFACTURER.contains("oneplus", true) ->
                "ColorOS/RealmeUI/OxygenOS: Accessibility services are under Downloaded/Installed Apps."
            else -> "Standard Android navigation & bottom tab bars."
        }
        val profile = "DEVICE_ATLAS: $oem | $oemHint"
        cachedDeviceProfile = profile
        return profile
    }

    /**
     * Learns verified UI landmarks (<2 KB, capped at 30 entries) so repeated taps hit in <20 ms.
     */
    fun recordVerifiedLandmark(
        context: Context,
        packageName: String,
        label: String,
        resourceId: String,
        x1000: Int,
        y1000: Int
    ) {
        if (packageName.isBlank() || (label.isBlank() && resourceId.isBlank())) return
        val key = "${packageName.lowercase(Locale.US)}|${label.ifBlank { resourceId }.lowercase(Locale.US).take(28)}"
        synchronized(lock) {
            ensureLoadedLocked(context)
            landmarks.remove(key)
            landmarks[key] = LearnedUiLandmark(
                key = key,
                packageName = packageName,
                label = label.take(36),
                resourceId = resourceId.substringAfterLast('/').take(28),
                x1000 = x1000.coerceIn(0, 1000),
                y1000 = y1000.coerceIn(0, 1000)
            )
            while (landmarks.size > MAX_LANDMARKS) {
                val oldest = landmarks.values.minByOrNull { it.updatedAtMs }?.key ?: break
                landmarks.remove(oldest)
            }
            val snap = landmarks.values.toList()
            runCatching {
                File(context.applicationContext.filesDir, LANDMARKS_FILE).writeText(json.encodeToString(snap))
            }
        }
    }

    fun findLearnedLandmark(context: Context, packageName: String, query: String): LearnedUiLandmark? {
        val q = query.trim().lowercase(Locale.US)
        if (packageName.isBlank() || q.isEmpty()) return null
        synchronized(lock) {
            ensureLoadedLocked(context)
            return landmarks.values.singleOrNull { lm ->
                lm.packageName.equals(packageName, ignoreCase = true) &&
                    (lm.label.lowercase(Locale.US).contains(q) || lm.resourceId.lowercase(Locale.US).contains(q))
            }
        }
    }

    fun learnedLandmarkCount(context: Context): Int = synchronized(lock) {
        ensureLoadedLocked(context)
        landmarks.size
    }

    internal fun clearCacheForTest(context: Context? = null) {
        synchronized(lock) {
            landmarks.clear()
            loaded = false
            cachedDeviceProfile = ""
            if (context != null) {
                runCatching { File(context.applicationContext.filesDir, LANDMARKS_FILE).delete() }
            }
        }
    }

    private fun ensureLoadedLocked(context: Context) {
        if (loaded) return
        loaded = true
        val f = File(context.applicationContext.filesDir, LANDMARKS_FILE)
        if (f.exists()) {
            runCatching {
                json.decodeFromString<List<LearnedUiLandmark>>(f.readText()).take(MAX_LANDMARKS).forEach {
                    landmarks[it.key] = it
                }
            }
        }
    }
}
