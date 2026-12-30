package ai.skydive.agent.capabilities

import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.agent.MediaAndFileHub
import ai.skydive.agent.permissions.PermissionChecker
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class SettingActionResult(
    val ok: Boolean,
    val detail: String,
    val valuePercent: Int? = null,
    val permissionOpened: Boolean = false,
    val needsYouTubeSearchFallback: Boolean = false
)

data class DeviceStateSnapshot(
    val batteryPercent: Int,
    val isCharging: Boolean,
    val wifiConnected: Boolean,
    val networkConnected: Boolean,
    val mediaVolumePercent: Int,
    val brightnessPercent: Int,
    val autoBrightness: Boolean,
    val dndEnabled: Boolean,
    val flashlightOn: Boolean,
    val foregroundPackage: String,
    val freeStorageBytes: Long
)

/**
 * Real Android System Settings, Hardware Torch, Alarms/Timers, Quick Panels,
 * Media Playback, and Device State hub.
 */
object SystemSettingsHub {

    @Volatile
    private var torchEnabledState: Boolean = false
    private val torchCallbackRegistered = AtomicBoolean(false)

    fun isFlashlightOn(context: Context): Boolean {
        ensureTorchCallback(context)
        return torchEnabledState
    }

    private val torchHandler by lazy {
        val ht = android.os.HandlerThread("SkydiveTorchCb").apply { start() }
        android.os.Handler(ht.looper)
    }

    private fun ensureTorchCallback(context: Context) {
        if (torchCallbackRegistered.get()) return
        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return
            if (!torchCallbackRegistered.compareAndSet(false, true)) return
            cm.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        torchEnabledState = enabled
                    }
                },
                torchHandler
            )
        }.onFailure {
            torchCallbackRegistered.set(false)
        }
    }

    fun setFlashlight(context: Context, enabled: Boolean? = null): SettingActionResult {
        ensureTorchCallback(context)
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return SettingActionResult(false, "Camera torch service isn't available on this device.")

        val torchCameraId = runCatching {
            cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val lensFacing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && (lensFacing == CameraCharacteristics.LENS_FACING_BACK || lensFacing == null)
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull() ?: return SettingActionResult(false, "This device doesn't have a hardware flashlight.")

        val next = enabled ?: !torchEnabledState
        return runCatching {
            cm.setTorchMode(torchCameraId, next)
            torchEnabledState = next
            SettingActionResult(
                ok = true,
                detail = if (next) "Turned flashlight on." else "Turned flashlight off."
            )
        }.getOrElse {
            SettingActionResult(false, "Couldn't switch the flashlight right now (camera may be in use).")
        }
    }

    fun setTimer(context: Context, durationSeconds: Int, label: String? = null, skipUi: Boolean = true): SettingActionResult {
        val safeSec = durationSeconds.coerceIn(1, 86_400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, safeSec)
            if (!label.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!skipUi) {
            SkydiveAccessibilityService.markExpectedTransition(null, 2800L)
        }
        val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        val mins = safeSec / 60
        val secs = safeSec % 60
        val humanDur = when {
            mins > 0 && secs > 0 -> "${mins}m ${secs}s"
            mins > 0 -> "$mins minute${if (mins == 1) "" else "s"}"
            else -> "$secs second${if (secs == 1) "" else "s"}"
        }
        return SettingActionResult(
            ok = ok,
            detail = if (ok) {
                "Started a timer for $humanDur" + (if (!label.isNullOrBlank()) " (${label.trim()})" else "") + "."
            } else {
                "Couldn't find a Clock app to set the timer."
            }
        )
    }

    fun setAlarm(
        context: Context,
        hour24: Int,
        minute: Int,
        label: String? = null,
        skipUi: Boolean = true
    ): SettingActionResult {
        val h = hour24.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, h)
            putExtra(AlarmClock.EXTRA_MINUTES, m)
            if (!label.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!skipUi) {
            SkydiveAccessibilityService.markExpectedTransition(null, 2800L)
        }
        val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        val amPm = if (h >= 12) "PM" else "AM"
        val h12 = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        val formatted = String.format(Locale.US, "%d:%02d %s", h12, m, amPm)
        return SettingActionResult(
            ok = ok,
            detail = if (ok) {
                "Set an alarm for $formatted" + (if (!label.isNullOrBlank()) " (${label.trim()})" else "") + "."
            } else {
                "Couldn't find a Clock app to set the alarm."
            }
        )
    }

    fun openUrl(context: Context, rawUrl: String): SettingActionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return SettingActionResult(false, "Please provide a URL to open.")
        val lower = trimmed.lowercase(Locale.US)
        val hasScheme = Regex("^[a-z][a-z0-9+.-]*:").containsMatchIn(lower)
        val normalized = if (hasScheme) trimmed else "https://$trimmed"
        val parsed = runCatching { Uri.parse(normalized) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "http" && scheme != "https") {
            return SettingActionResult(false, "Blocked unsafe URL scheme '$scheme:'. Only http:// and https:// links are allowed.")
        }
        val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        SkydiveAccessibilityService.markExpectedTransition(null, 3000L)
        ai.skydive.agent.voice.LaunchAudioProtection.arm()
        val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        return SettingActionResult(
            ok = ok,
            detail = if (ok) "Opened $normalized." else "Couldn't open $normalized on this phone."
        )
    }

    fun setVolume(
        context: Context,
        streamName: String = "media",
        action: String? = null,
        levelPercent: Int? = null
    ): SettingActionResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return SettingActionResult(false, "Audio service isn't available right now.")

        val streamType = when (streamName.trim().lowercase(Locale.US)) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call", "voice", "voice_call" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val maxVol = am.getStreamMaxVolume(streamType).coerceAtLeast(1)

        if (levelPercent != null) {
            val pct = levelPercent.coerceIn(0, 100)
            val targetIdx = ((pct / 100.0) * maxVol).toInt().coerceIn(0, maxVol)
            val applied = runCatching {
                am.setStreamVolume(streamType, targetIdx, AudioManager.FLAG_SHOW_UI)
                true
            }.getOrDefault(false)
            return if (applied) {
                SettingActionResult(true, "Set $streamName volume to $pct%.", valuePercent = pct)
            } else {
                SettingActionResult(false, "Couldn't change $streamName volume (check Do Not Disturb permission).")
            }
        }

        val act = action?.trim()?.lowercase(Locale.US) ?: "up"
        when (act) {
            "up", "raise", "louder" -> runCatching {
                am.adjustStreamVolume(streamType, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            }
            "down", "lower", "quieter" -> runCatching {
                am.adjustStreamVolume(streamType, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            }
            "mute", "silent" -> runCatching {
                am.adjustStreamVolume(streamType, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            }
            "unmute" -> runCatching {
                am.adjustStreamVolume(streamType, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            }
            "max", "full" -> runCatching {
                am.setStreamVolume(streamType, maxVol, AudioManager.FLAG_SHOW_UI)
            }
            "level" -> {
                val cur = am.getStreamVolume(streamType)
                val pct = ((cur * 100.0) / maxVol).toInt().coerceIn(0, 100)
                return SettingActionResult(true, "$streamName volume is at $pct%.", valuePercent = pct)
            }
            else -> return SettingActionResult(false, "Use up, down, mute, unmute, max, or a percent level.")
        }

        val current = am.getStreamVolume(streamType)
        val pct = ((current * 100.0) / maxVol).toInt().coerceIn(0, 100)
        return SettingActionResult(true, "Updated $streamName volume ($pct%).", valuePercent = pct)
    }

    fun setBrightness(context: Context, levelPercent: Int?, auto: Boolean?): SettingActionResult {
        if (!Settings.System.canWrite(context)) {
            PermissionChecker.openWriteSettings(context)
            return SettingActionResult(
                ok = false,
                detail = "Please allow 'Modify system settings' for JARVIS AI on the screen that just opened.",
                permissionOpened = true
            )
        }

        val resolver = context.contentResolver
        if (auto != null) {
            val mode = if (auto) {
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            } else {
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            }
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
            if (auto && levelPercent == null) {
                return SettingActionResult(true, "Turned auto-brightness on.")
            }
        }

        if (levelPercent != null) {
            val pct = levelPercent.coerceIn(1, 100)
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val raw = ((pct / 100.0) * 255.0).toInt().coerceIn(2, 255)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, raw)
            return SettingActionResult(true, "Set screen brightness to $pct%.", valuePercent = pct)
        }

        return SettingActionResult(true, "Brightness updated.")
    }

    fun setScreenTimeout(context: Context, seconds: Int): SettingActionResult {
        if (!Settings.System.canWrite(context)) {
            PermissionChecker.openWriteSettings(context)
            return SettingActionResult(
                ok = false,
                detail = "Allow 'Modify system settings' for JARVIS AI to change screen timeout.",
                permissionOpened = true
            )
        }
        val safeSec = seconds.coerceIn(15, 1800)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, safeSec * 1000)
        return SettingActionResult(true, "Set screen timeout to $safeSec seconds.")
    }

    fun setAutoRotate(context: Context, enabled: Boolean): SettingActionResult {
        if (!Settings.System.canWrite(context)) {
            PermissionChecker.openWriteSettings(context)
            return SettingActionResult(
                ok = false,
                detail = "Allow 'Modify system settings' for JARVIS AI to change auto-rotate.",
                permissionOpened = true
            )
        }
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.ACCELEROMETER_ROTATION,
            if (enabled) 1 else 0
        )
        return SettingActionResult(true, if (enabled) "Turned auto-rotate on." else "Turned auto-rotate off.")
    }

    fun setDnd(context: Context, enabled: Boolean): SettingActionResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return SettingActionResult(false, "Notification service isn't available.")

        if (!nm.isNotificationPolicyAccessGranted) {
            PermissionChecker.openDndSettings(context)
            return SettingActionResult(
                ok = false,
                detail = "Allow Do Not Disturb access for JARVIS AI on the screen that just opened.",
                permissionOpened = true
            )
        }

        val filter = if (enabled) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        nm.setInterruptionFilter(filter)
        return SettingActionResult(
            true,
            if (enabled) "Do Not Disturb is now on." else "Do Not Disturb is now off."
        )
    }

    /**
     * Opens official Android 10+ Settings.Panel floating quick sheets (Wi-Fi, Internet,
     * Volume, NFC) or system settings pages for Bluetooth, Display, Battery, Airplane, Storage, Apps, Developer.
     */
    fun openSystemPanel(context: Context, panel: String): SettingActionResult {
        val (opened, detail) = ai.skydive.agent.brain.DeviceCornerAtlas.openSettingsCorner(context, panel)
        return SettingActionResult(ok = opened, detail = detail)
    }

    fun playMusic(context: Context, query: String, appPackage: String? = null): SettingActionResult {
        val trimmed = query.trim()

        // 1. Check downloaded audio files on device (match ALL tokens so "hanuman chalisa" hits "Shri_Hanuman_Chalisa.mp3")
        if (trimmed.isNotEmpty() && appPackage.isNullOrBlank()) {
            val localAudio = MediaAndFileHub.listMediaFiles(context, "audio", 60)
            val tokens = trimmed.lowercase(Locale.US).split(Regex("\\s+")).filter { it.length >= 2 }
            val match = localAudio.firstOrNull { f ->
                val fn = f.name.lowercase(Locale.US)
                fn.contains(trimmed.lowercase(Locale.US)) || (tokens.isNotEmpty() && tokens.all { fn.contains(it) })
            }
            if (match != null) {
                val playIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(match.contentUri), match.mimeType.ifBlank { "audio/*" })
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                SkydiveAccessibilityService.markExpectedTransition(null, 3500L)
                ai.skydive.agent.voice.LaunchAudioProtection.arm()
                val started = runCatching { context.startActivity(playIntent); true }.getOrDefault(false)
                if (started) {
                    return SettingActionResult(true, "Playing \"${match.name}\" from your music.")
                }
            }
        }

        val pm = context.packageManager
        val isGeneric = trimmed.isEmpty() || trimmed.lowercase(Locale.US) in setOf("music", "song", "songs", "a song", "gana")
        val targetPkg = appPackage?.trim()?.takeIf { it.isNotEmpty() }

        // 2. If user asked for a specific song on YouTube (or no dedicated player handles MEDIA_PLAY_FROM_SEARCH),
        //    NEVER drop them onto YouTube's blank Home screen — route cleanly to YouTube search + autoplay!
        if (targetPkg == "com.google.android.youtube" && !isGeneric) {
            return SettingActionResult(
                ok = false,
                detail = "Searching YouTube for \"$trimmed\".",
                needsYouTubeSearchFallback = true
            )
        }

        val candidateMusicPkgs = if (targetPkg != null) {
            listOf(targetPkg)
        } else {
            listOf("com.spotify.music", "com.google.android.apps.youtube.music")
        }

        // Try direct MEDIA_PLAY_FROM_SEARCH inside Spotify / YouTube Music first
        if (!isGeneric) {
            for (pkg in candidateMusicPkgs) {
                if (pm.getLaunchIntentForPackage(pkg) == null) continue
                val targeted = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    setPackage(pkg)
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    putExtra(SearchManager.QUERY, trimmed)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (targeted.resolveActivity(pm) != null) {
                    SkydiveAccessibilityService.markExpectedTransition(pkg, 4000L)
                    ai.skydive.agent.voice.LaunchAudioProtection.arm()
                    if (runCatching { context.startActivity(targeted); true }.getOrDefault(false)) {
                        val appLabel = when (pkg) {
                            "com.spotify.music" -> "Spotify"
                            "com.google.android.apps.youtube.music" -> "YouTube Music"
                            else -> "music"
                        }
                        return SettingActionResult(true, "Playing \"$trimmed\" on $appLabel.")
                    }
                }
            }
            // Fall back to YouTube search + autoplay when no dedicated music player accepted the search query!
            return SettingActionResult(
                ok = false,
                detail = "Opening \"$trimmed\" on YouTube.",
                needsYouTubeSearchFallback = true
            )
        }

        // Generic "open music" / "play music": just launch the user's best installed music app
        val fallbackPkg = listOf(
            targetPkg,
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.google.android.youtube"
        ).filterNotNull().firstOrNull { pm.getLaunchIntentForPackage(it) != null }
        if (fallbackPkg != null) {
            val launch = pm.getLaunchIntentForPackage(fallbackPkg)?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (launch != null) {
                SkydiveAccessibilityService.markExpectedTransition(fallbackPkg, 3500L)
                ai.skydive.agent.voice.LaunchAudioProtection.arm()
                if (runCatching { context.startActivity(launch); true }.getOrDefault(false)) {
                    return SettingActionResult(true, "Opening your music player.")
                }
            }
        }
        return SettingActionResult(false, "I couldn't find a music player installed on this phone.")
    }

    fun mediaControl(context: Context, action: String): SettingActionResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return SettingActionResult(false, "Audio service isn't available right now.")

        val keyCode = when (action.trim().lowercase(Locale.US)) {
            "play", "resume" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return SettingActionResult(false, "Use play, pause, play_pause, next, previous, or stop.")
        }

        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        val dispatched = runCatching {
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            true
        }.getOrDefault(false)

        val friendly = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> "Resumed playback."
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "Paused playback."
            KeyEvent.KEYCODE_MEDIA_NEXT -> "Skipped to the next track."
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Went back to the previous track."
            KeyEvent.KEYCODE_MEDIA_STOP -> "Stopped playback."
            else -> "Toggled play/pause."
        }
        return SettingActionResult(dispatched, if (dispatched) friendly else "Couldn't send media control.")
    }

    /**
     * Sets a local photo (or the latest photo from the Gallery when [pathOrUri] is blank)
     * as Home screen, Lock screen, or Both wallpapers using Android's WallpaperManager.
     */
    fun setWallpaper(
        context: Context,
        pathOrUri: String? = null,
        target: String = "both"
    ): SettingActionResult {
        val chosenRef = pathOrUri?.trim()?.takeIf { it.isNotEmpty() }
            ?: MediaAndFileHub.listMediaFiles(context, "image", 1).firstOrNull()?.contentUri
            ?: return SettingActionResult(false, "I could not find a photo to set as your wallpaper.")

        val bmp = runCatching {
            val openStream: () -> java.io.InputStream? = {
                if (chosenRef.startsWith("content://")) {
                    context.contentResolver.openInputStream(Uri.parse(chosenRef))
                } else {
                    val cleanPath = chosenRef.removePrefix("file://")
                    ai.skydive.agent.agent.MediaAndFileHub.resolveConfinedFile(context, cleanPath).inputStream()
                }
            }
            val dm = context.resources.displayMetrics
            val maxDim = maxOf(dm.widthPixels, dm.heightPixels, 1440)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream()?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDim * 2) sample *= 2
            val decodeOpts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            openStream()?.use { android.graphics.BitmapFactory.decodeStream(it, null, decodeOpts) }
        }.getOrNull() ?: return SettingActionResult(false, "I could not read that image to apply as wallpaper.")

        val wm = android.app.WallpaperManager.getInstance(context)
        val ok = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                val flags = when (target.trim().lowercase(Locale.US)) {
                    "home" -> android.app.WallpaperManager.FLAG_SYSTEM
                    "lock" -> android.app.WallpaperManager.FLAG_LOCK
                    else -> android.app.WallpaperManager.FLAG_SYSTEM or android.app.WallpaperManager.FLAG_LOCK
                }
                wm.setBitmap(bmp, null, true, flags)
            } else {
                wm.setBitmap(bmp)
            }
            true
        }.getOrDefault(false)
        runCatching { bmp.recycle() }
        return if (ok) {
            SettingActionResult(true, "Your wallpaper has been updated.")
        } else {
            SettingActionResult(false, "I could not apply that wallpaper right now.")
        }
    }

    /**
     * Opens the user's email composer pre-filled for safe review before sending.
     */
    fun openEmailComposer(
        context: Context,
        to: String = "",
        subject: String = "",
        body: String = ""
    ): SettingActionResult {
        val cleanTo = to.trim()
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse(if (cleanTo.isNotEmpty()) "mailto:$cleanTo" else "mailto:")
            if (cleanTo.isNotEmpty()) putExtra(Intent.EXTRA_EMAIL, arrayOf(cleanTo))
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject.trim())
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        SkydiveAccessibilityService.markExpectedTransition(null, 3500L)
        val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        return if (ok) {
            SettingActionResult(
                true,
                if (cleanTo.isNotEmpty()) "Opened your email draft to $cleanTo for review."
                else "Opened your email composer with the draft ready."
            )
        } else {
            SettingActionResult(false, "I could not find an email app on this device.")
        }
    }

    fun getDeviceState(context: Context): DeviceStateSnapshot {
        ensureTorchCallback(context)
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = when {
            level >= 0 && scale > 0 -> ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            bm != null -> bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
            else -> -1
        }
        val bStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = bStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            bStatus == BatteryManager.BATTERY_STATUS_FULL ||
            (bm?.isCharging == true)

        var wifi = false
        var net = false
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null) {
                net = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volPct = if (am != null) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((cur * 100.0) / max).toInt().coerceIn(0, 100)
        } else 0

        val rawBright = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        }.getOrDefault(128)
        val autoBright = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }.getOrDefault(false)

        val dnd = runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)

        val freeBytes = runCatching {
            StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        }.getOrDefault(0L)

        return DeviceStateSnapshot(
            batteryPercent = batteryPct,
            isCharging = charging,
            wifiConnected = wifi,
            networkConnected = net,
            mediaVolumePercent = volPct,
            brightnessPercent = ((rawBright * 100.0) / 255.0).toInt().coerceIn(0, 100),
            autoBrightness = autoBright,
            dndEnabled = dnd,
            flashlightOn = torchEnabledState,
            foregroundPackage = SkydiveAccessibilityService.foregroundPackage(),
            freeStorageBytes = freeBytes
        )
    }
}
