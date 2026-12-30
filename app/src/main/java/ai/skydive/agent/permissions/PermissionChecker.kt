package ai.skydive.agent.permissions

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.overlay.OverlayService
import ai.skydive.agent.service.SkydiveNotificationService

data class SkydivePermissionsState(
    val allFilesAndMedia: Boolean = false,
    val screenControl: Boolean = false,
    val floatingHelper: Boolean = false,
    val microphone: Boolean = false,
    val backgroundAlert: Boolean = false,
    val contacts: Boolean = false,
    val callPhone: Boolean = false,
    val writeSettings: Boolean = false,
    val dndPolicy: Boolean = false,
    val sendSms: Boolean = false,
    val notificationReader: Boolean = false,
    val batteryUnrestricted: Boolean = false
) {
    val canContinue: Boolean
        get() = if (!ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
            microphone
        } else {
            screenControl && floatingHelper && microphone
        }

    val coreReadyCount: Int
        get() = if (!ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
            if (microphone) 1 else 0
        } else {
            listOf(screenControl, floatingHelper, microphone).count { it }
        }

    val missingCoreLabels: List<String>
        get() = buildList {
            if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
                if (!screenControl) add("Screen Control")
                if (!floatingHelper) add("Floating Overlay")
            }
            if (!microphone) add("Microphone")
        }
}

object PermissionChecker {

    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    fun checkAll(context: Context): SkydivePermissionsState = SkydivePermissionsState(
        allFilesAndMedia = false,
        screenControl = ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL && isAccessibilityEnabled(context),
        floatingHelper = ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL && Settings.canDrawOverlays(context),
        microphone = hasPermission(context, Manifest.permission.RECORD_AUDIO),
        backgroundAlert = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        },
        contacts = false,
        callPhone = false,
        writeSettings = false,
        dndPolicy = false,
        sendSms = false,
        notificationReader = false,
        batteryUnrestricted = isIgnoringBatteryOptimizations(context)
    )

    fun hasAllFilesOrMedia(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            return true
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ||
                hasPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ||
                hasPermission(context, Manifest.permission.READ_MEDIA_AUDIO) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    hasPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        } else {
            hasPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (SkydiveAccessibilityService.instance != null) return true
        val cn = ComponentName(context, SkydiveAccessibilityService::class.java)
        val expectedFull = cn.flattenToString()
        val expectedShort = cn.flattenToShortString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { raw ->
            val entry = raw.trim()
            entry.equals(expectedFull, ignoreCase = true) ||
                entry.equals(expectedShort, ignoreCase = true) ||
                (entry.startsWith("${context.packageName}/", ignoreCase = true) &&
                    entry.endsWith("SkydiveAccessibilityService", ignoreCase = true))
        }
    }

    fun isDndPolicyGranted(context: Context): Boolean = runCatching {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.isNotificationPolicyAccessGranted == true
    }.getOrDefault(false)

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Suspends JARVIS AI's floating overlay before opening sensitive system Settings screens so Android's
     * tapjacking protection ("an app is obscuring a permission request") never blocks the
     * Accessibility switch or App Info restricted-settings menu.
     */
    fun pauseOverlayForSystemSettings(context: Context) {
        if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
            OverlayService.stop(context.applicationContext)
        }
    }

    fun buildAccessibilitySettingsIntent(context: Context): Intent {
        val componentKey = ComponentName(context, SkydiveAccessibilityService::class.java).flattenToString()
        val args = Bundle().apply {
            putString(EXTRA_FRAGMENT_ARG_KEY, componentKey)
        }
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra(EXTRA_FRAGMENT_ARG_KEY, componentKey)
            putExtra(EXTRA_SHOW_FRAGMENT_ARGS, args)
        }
    }

    fun openAllFilesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.onFailure {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }

    fun openAccessibilitySettings(context: Context) {
        if (!isAccessibilityEnabled(context)) {
            pauseOverlayForSystemSettings(context)
        }
        val deepLinkOk = runCatching {
            context.startActivity(buildAccessibilitySettingsIntent(context))
            true
        }.getOrDefault(false)
        if (!deepLinkOk) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            }
        }
    }

    fun openOverlaySettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
        }
    }

    fun openWriteSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openDndSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openNotificationReaderSettings(context: Context) {
        SkydiveNotificationService.openSettings(context)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun openAppInfoSettings(context: Context) {
        if (!isAccessibilityEnabled(context)) {
            pauseOverlayForSystemSettings(context)
        }
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
        }
    }
}
