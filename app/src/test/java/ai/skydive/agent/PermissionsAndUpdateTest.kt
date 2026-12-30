package ai.skydive.agent

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import ai.skydive.agent.core.AppUpdateChecker
import ai.skydive.agent.permissions.PermissionChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PermissionsAndUpdateTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun sideloadManifestHasOnlySimplePermissionsAndExportedAccessibilityService() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
        )
        val perms = info.requestedPermissions.orEmpty().map { it.substringAfterLast('.') }.toSet()
        val services = info.services.orEmpty()

        // High-risk clutter permissions must NOT be declared in ANY build flavor
        val forbiddenPerms = setOf(
            "CALL_PHONE",
            "SEND_SMS",
            "READ_SMS",
            "RECEIVE_SMS",
            "READ_CONTACTS",
            "MANAGE_EXTERNAL_STORAGE",
            "READ_MEDIA_IMAGES",
            "READ_MEDIA_VIDEO",
            "READ_MEDIA_AUDIO",
            "READ_MEDIA_VISUAL_USER_SELECTED",
            "READ_EXTERNAL_STORAGE",
            "WRITE_EXTERNAL_STORAGE",
            "WRITE_SETTINGS",
            "ACCESS_NOTIFICATION_POLICY",
            "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            "REQUEST_INSTALL_PACKAGES"
        )
        val unexpected = perms.intersect(forbiddenPerms)
        assertTrue("Manifest should not declare removed permissions: $unexpected", unexpected.isEmpty())

        // NotificationListenerService must not be declared (keeps permissions minimal & avoids extra restricted lock)
        assertTrue(
            "SkydiveNotificationService must not be registered in manifest",
            services.none { it.name.endsWith("SkydiveNotificationService") }
        )

        // Core permissions present across flavors
        assertTrue("RECORD_AUDIO required for voice", "RECORD_AUDIO" in perms)
        assertTrue("POST_NOTIFICATIONS required for notifications", "POST_NOTIFICATIONS" in perms)

        if (BuildConfig.ENABLE_SCREEN_CONTROL) {
            assertTrue("SYSTEM_ALERT_WINDOW required for floating overlay", "SYSTEM_ALERT_WINDOW" in perms)
            val a11yService = services.firstOrNull { it.name.endsWith("SkydiveAccessibilityService") }
            assertNotNull("SkydiveAccessibilityService must be declared in sideload", a11yService)
            assertTrue(
                "AccessibilityService MUST be exported=true for Android 12-16 OEM binding",
                a11yService!!.exported
            )
            assertEquals(
                android.Manifest.permission.BIND_ACCESSIBILITY_SERVICE,
                a11yService.permission
            )
        }
    }

    @Test
    fun accessibilitySettingsIntentIncludesComponentDeepLink() {
        val intent = PermissionChecker.buildAccessibilitySettingsIntent(context)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, intent.action)
        val key = intent.getStringExtra(":settings:fragment_args_key")
        assertNotNull(key)
        assertTrue(key!!.contains("SkydiveAccessibilityService"))
    }

    @Test
    fun appUpdateCheckerComparesSemverAndParsesGithubRelease() {
        assertTrue(AppUpdateChecker.isNewerVersion("v4.7.1", "4.7.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("4.8.0", "4.7.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("5.0.0", "4.9.9"))
        assertFalse(AppUpdateChecker.isNewerVersion("v4.7.0", "4.7.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("v4.6.3", "4.7.0"))

        val sampleRelease = """
            {
              "tag_name": "v4.8.0",
              "name": "Jarvis AI v4.8.0",
              "html_url": "https://github.com/jarvis-ai-1-8/jarvis-ai-releases/releases/tag/v4.8.0",
              "body": "## What's New\n- Simple 4-permission setup\n- Faster Screen Control unlock\n- SHA-256: abc123",
              "assets": [
                {
                  "name": "Jarvis-AI-v4.8.0.apk",
                  "browser_download_url": "https://github.com/jarvis-ai-1-8/jarvis-ai-releases/releases/download/v4.8.0/Jarvis-AI-v4.8.0.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateChecker.parseReleaseJson(sampleRelease, currentVersion = "4.7.0")
        assertNotNull(parsed)
        assertEquals("v4.8.0", parsed!!.versionTag)
        assertEquals("4.8.0", parsed.versionName)
        assertEquals(
            "https://github.com/jarvis-ai-1-8/jarvis-ai-releases/releases/download/v4.8.0/Jarvis-AI-v4.8.0.apk",
            parsed.downloadUrl
        )
        assertFalse(parsed.summary.contains("SHA-256"))

        // Same or older version returns null
        assertNull(AppUpdateChecker.parseReleaseJson(sampleRelease, currentVersion = "4.8.0"))
        assertNull(AppUpdateChecker.parseReleaseJson(sampleRelease, currentVersion = "4.9.0"))
    }
}
