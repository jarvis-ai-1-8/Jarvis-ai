package ai.skydive.agent.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import ai.skydive.agent.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val versionTag: String,
    val versionName: String,
    val title: String,
    val summary: String,
    val downloadUrl: String,
    val releasePageUrl: String
)

/**
 * Lightweight, zero-extra-permission in-app update checker backed by GitHub Releases.
 * Uses only INTERNET (never REQUEST_INSTALL_PACKAGES) and hands off APK downloads cleanly
 * to the system browser so every user gets notified when a new Jarvis AI release ships.
 */
object AppUpdateChecker {

    const val RELEASES_API_URL = "https://api.github.com/repos/jarvis-ai-1-8/Jarvis-ai/releases/latest"
    const val RELEASES_PAGE_URL = "https://github.com/jarvis-ai-1-8/Jarvis-ai/releases/latest"

    private const val PREFS_NAME = "jarvis-ai_app_updates"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_DISMISSED_TAG = "dismissed_tag"
    private const val KEY_CACHED_TAG = "cached_tag"
    private const val KEY_CACHED_TITLE = "cached_title"
    private const val KEY_CACHED_SUMMARY = "cached_summary"
    private const val KEY_CACHED_DOWNLOAD_URL = "cached_download_url"
    private const val KEY_CACHED_RELEASE_URL = "cached_release_url"
    private const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    private val json = Json { ignoreUnknownKeys = true }

    internal fun parseVersionParts(raw: String): List<Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V")
        val numericPrefix = clean.substringBefore('-').substringBefore('+')
        return numericPrefix
            .split('.')
            .mapNotNull { segment ->
                segment.takeWhile { it.isDigit() }.toIntOrNull()
            }
    }

    internal fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val remote = parseVersionParts(remoteVersion)
        val current = parseVersionParts(currentVersion)
        if (remote.isEmpty() || current.isEmpty()) return false
        val maxLen = maxOf(remote.size, current.size)
        for (i in 0 until maxLen) {
            val r = remote.getOrElse(i) { 0 }
            val c = current.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    internal fun parseReleaseJson(
        rawJson: String,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): AppUpdateInfo? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val tag = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tag.isEmpty() || !isNewerVersion(tag, currentVersion)) return null

        val cleanVersion = tag.removePrefix("v").removePrefix("V")
        val title = root["name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "Jarvis AI v$cleanVersion"
        val releasePage = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.startsWith("https://") }
            ?: RELEASES_PAGE_URL

        val apkUrl = root["assets"]
            ?.let { runCatching { it.jsonArray }.getOrNull() }
            ?.firstNotNullOfOrNull { el ->
                val obj = runCatching { el.jsonObject }.getOrNull() ?: return@firstNotNullOfOrNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) url else null
            } ?: releasePage

        val body = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val summary = body
            .lineSequence()
            .map { it.trim().trimStart('#', '-', '*', '•', ' ') }
            .filter { it.isNotBlank() && !it.startsWith("SHA-256", ignoreCase = true) }
            .take(2)
            .joinToString(" · ")
            .take(180)
            .ifBlank { "Simple permissions & improved Screen Control setup." }

        return AppUpdateInfo(
            versionTag = tag,
            versionName = cleanVersion,
            title = title,
            summary = summary,
            downloadUrl = apkUrl,
            releasePageUrl = releasePage
        )
    }

    fun getCachedUpdate(context: Context, includeDismissed: Boolean = false): AppUpdateInfo? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val tag = prefs.getString(KEY_CACHED_TAG, "").orEmpty()
        if (tag.isEmpty() || !isNewerVersion(tag, BuildConfig.VERSION_NAME)) return null
        if (!includeDismissed && prefs.getString(KEY_DISMISSED_TAG, "") == tag) return null
        val dl = prefs.getString(KEY_CACHED_DOWNLOAD_URL, RELEASES_PAGE_URL).orEmpty().ifBlank { RELEASES_PAGE_URL }
        val page = prefs.getString(KEY_CACHED_RELEASE_URL, RELEASES_PAGE_URL).orEmpty().ifBlank { RELEASES_PAGE_URL }
        return AppUpdateInfo(
            versionTag = tag,
            versionName = tag.removePrefix("v").removePrefix("V"),
            title = prefs.getString(KEY_CACHED_TITLE, "Jarvis AI $tag").orEmpty(),
            summary = prefs.getString(KEY_CACHED_SUMMARY, "").orEmpty(),
            downloadUrl = dl,
            releasePageUrl = page
        )
    }

    fun dismissUpdate(context: Context, versionTag: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DISMISSED_TAG, versionTag)
            .apply()
    }

    fun checkForUpdate(context: Context, force: Boolean = false): AppUpdateInfo? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (!force && now - lastCheck < CHECK_INTERVAL_MS) {
            return getCachedUpdate(context, includeDismissed = false)
        }

        val fetched = runCatching {
            val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Jarvis-AI/${BuildConfig.VERSION_NAME}")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull() ?: return getCachedUpdate(context, includeDismissed = force)

        prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()
        val parsed = parseReleaseJson(fetched, BuildConfig.VERSION_NAME)
        if (parsed == null) {
            prefs.edit().remove(KEY_CACHED_TAG).apply()
            return null
        }

        prefs.edit()
            .putString(KEY_CACHED_TAG, parsed.versionTag)
            .putString(KEY_CACHED_TITLE, parsed.title)
            .putString(KEY_CACHED_SUMMARY, parsed.summary)
            .putString(KEY_CACHED_DOWNLOAD_URL, parsed.downloadUrl)
            .putString(KEY_CACHED_RELEASE_URL, parsed.releasePageUrl)
            .apply()

        if (!force && prefs.getString(KEY_DISMISSED_TAG, "") == parsed.versionTag) {
            return null
        }
        return parsed
    }

    fun openDownload(context: Context, update: AppUpdateInfo? = null): Boolean {
        val targetUrl = update?.downloadUrl?.takeIf { it.startsWith("https://") } ?: RELEASES_PAGE_URL
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
    }
}
