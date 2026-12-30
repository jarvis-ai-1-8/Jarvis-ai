package ai.skydive.agent.agent

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale

data class FileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val contentUri: String? = null
)

data class MediaFileEntry(
    val name: String,
    val path: String,
    val contentUri: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val mimeType: String,
    val dateModifiedSec: Long
)

data class TextFileSlice(
    val path: String,
    val sizeBytes: Long,
    val bytesRead: Int,
    val truncated: Boolean,
    val content: String
)

/**
 * Unified, path-confined Android file & MediaStore hub.
 * Supports full storage access (MANAGE_EXTERNAL_STORAGE on Android 11+) with automatic
 * MediaStore fallback, plus zero-click Intent.ACTION_SEND sharing directly to apps like YouTube.
 */
object MediaAndFileHub {

    private const val MAX_WALK_NODES = 4_000
    private const val MAX_WALK_DEPTH = 6
    private const val DEFAULT_MAX_TEXT_BYTES = 65_536

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }

    private fun allowedRoots(context: Context): List<File> {
        val roots = ArrayList<File>(3)
        runCatching { Environment.getExternalStorageDirectory()?.canonicalFile }
            .getOrNull()?.let { roots.add(it) }
        runCatching { context.getExternalFilesDir(null)?.canonicalFile }
            .getOrNull()?.let { roots.add(it) }
        runCatching { context.filesDir?.canonicalFile }
            .getOrNull()?.let { roots.add(it) }
        return roots.distinctBy { it.path }
    }

    /**
     * Resolves [rawPath] strictly within allowed user storage roots, blocking `..` traversal
     * and symlink escapes outside user storage.
     */
    fun resolveConfinedFile(context: Context, rawPath: String?): File {
        val roots = allowedRoots(context)
        val primaryRoot = roots.firstOrNull()
            ?: throw SecurityException("No accessible storage root available")

        val cleaned = rawPath?.trim().orEmpty()
        val candidate = when {
            cleaned.isEmpty() || cleaned == "/" || cleaned == "~" -> primaryRoot
            cleaned.startsWith("/") -> File(cleaned)
            else -> File(primaryRoot, cleaned)
        }

        val canonical = candidate.canonicalFile
        val permitted = roots.any { root ->
            canonical.path == root.path || canonical.path.startsWith(root.path + File.separator)
        }
        if (!permitted) {
            throw SecurityException("Access denied: path escapes permitted user storage roots")
        }
        return canonical
    }

    fun listFiles(context: Context, dirPath: String?, limit: Int = 50): List<FileEntry> {
        val cappedLimit = limit.coerceIn(1, 200)
        val dir = resolveConfinedFile(context, dirPath)
        if (!dir.exists()) {
            throw IllegalArgumentException("Directory does not exist: ${dir.path}")
        }
        if (!dir.isDirectory) {
            return listOf(toFileEntry(dir))
        }

        val children = dir.listFiles()
        if (children == null) {
            // Fall back to MediaStore downloads/media listing if MANAGE_EXTERNAL_STORAGE is not granted
            return listMediaFiles(context, "download", cappedLimit).map { m ->
                FileEntry(
                    name = m.name,
                    path = m.path,
                    isDirectory = false,
                    sizeBytes = m.sizeBytes,
                    lastModifiedMs = m.dateModifiedSec * 1000L,
                    mimeType = m.mimeType,
                    contentUri = m.contentUri
                )
            }
        }

        return children
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenByDescending { it.lastModified() })
            .take(cappedLimit)
            .map { toFileEntry(it) }
    }

    fun searchFiles(
        context: Context,
        query: String,
        extensions: List<String> = emptyList(),
        limit: Int = 30
    ): List<FileEntry> {
        val trimmedQuery = query.trim().lowercase(Locale.US)
        val normalizedExts = extensions
            .map { it.trim().trimStart('.').lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        val cappedLimit = limit.coerceIn(1, 100)

        val results = ArrayList<FileEntry>(cappedLimit)
        val root = runCatching { resolveConfinedFile(context, null) }.getOrNull()

        if (root != null && root.canRead() && hasAllFilesAccess()) {
            val queue = ArrayDeque<Pair<File, Int>>()
            queue.add(root to 0)
            var visited = 0

            while (queue.isNotEmpty() && results.size < cappedLimit && visited < MAX_WALK_NODES) {
                val (current, depth) = queue.removeFirst()
                val children = current.listFiles() ?: continue
                for (child in children) {
                    visited++
                    if (visited > MAX_WALK_NODES) break
                    val nameLower = child.name.lowercase(Locale.US)
                    if (nameLower.startsWith(".")) continue
                    if (child.isDirectory) {
                        if (depth < MAX_WALK_DEPTH && nameLower != "android") {
                            queue.add(child to (depth + 1))
                        }
                        continue
                    }
                    val ext = child.extension.lowercase(Locale.US)
                    val queryMatches = trimmedQuery.isEmpty() || nameLower.contains(trimmedQuery)
                    val extMatches = normalizedExts.isEmpty() || ext in normalizedExts
                    if (queryMatches && extMatches) {
                        results.add(toFileEntry(child))
                        if (results.size >= cappedLimit) break
                    }
                }
            }
            if (results.isNotEmpty()) {
                return results.sortedByDescending { it.lastModifiedMs }
            }
        }

        // MediaStore fallback (works even without MANAGE_EXTERNAL_STORAGE)
        val mediaKinds = listOf("video", "image", "audio", "download")
        val seenUris = HashSet<String>()
        for (kind in mediaKinds) {
            for (item in listMediaFiles(context, kind, cappedLimit)) {
                if (!seenUris.add(item.contentUri)) continue
                val nameLower = item.name.lowercase(Locale.US)
                val ext = item.name.substringAfterLast('.', "").lowercase(Locale.US)
                val queryMatches = trimmedQuery.isEmpty() || nameLower.contains(trimmedQuery)
                val extMatches = normalizedExts.isEmpty() || ext in normalizedExts
                if (queryMatches && extMatches) {
                    results.add(
                        FileEntry(
                            name = item.name,
                            path = item.path,
                            isDirectory = false,
                            sizeBytes = item.sizeBytes,
                            lastModifiedMs = item.dateModifiedSec * 1000L,
                            mimeType = item.mimeType,
                            contentUri = item.contentUri
                        )
                    )
                    if (results.size >= cappedLimit) return results
                }
            }
        }
        return results
    }

    fun listMediaFiles(context: Context, kind: String, limit: Int = 25): List<MediaFileEntry> {
        val cappedLimit = limit.coerceIn(1, 100)
        val normalizedKind = kind.trim().lowercase(Locale.US)

        val collectionUri: Uri = when (normalizedKind) {
            "video", "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "image", "images", "photo", "photos" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "audio", "music" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            "download", "downloads" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            else -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val hasDuration = normalizedKind in setOf("video", "videos", "audio", "music")
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.MediaColumns.DATA)
            }
            if (hasDuration) {
                add(MediaStore.MediaColumns.DURATION)
            }
        }.toTypedArray()

        val items = ArrayList<MediaFileEntry>(cappedLimit)
        runCatching {
            context.contentResolver.query(
                collectionUri,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else -1
                @Suppress("DEPRECATION")
                val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val durationCol = if (hasDuration) cursor.getColumnIndex(MediaStore.MediaColumns.DURATION) else -1

                while (cursor.moveToNext() && items.size < cappedLimit) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.safeString(nameCol) ?: "file_$id"
                    val size = cursor.safeLong(sizeCol)
                    val mime = cursor.safeString(mimeCol) ?: guessMimeType(name)
                    val modified = cursor.safeLong(dateCol)
                    val duration = if (durationCol >= 0) cursor.safeLong(durationCol) else 0L
                    val relOrData = when {
                        relPathCol >= 0 -> {
                            val rel = cursor.safeString(relPathCol).orEmpty()
                            "/storage/emulated/0/${rel.trimStart('/')}$name"
                        }
                        dataCol >= 0 -> cursor.safeString(dataCol) ?: name
                        else -> name
                    }
                    val contentUri = ContentUris.withAppendedId(collectionUri, id).toString()
                    items.add(
                        MediaFileEntry(
                            name = name,
                            path = relOrData,
                            contentUri = contentUri,
                            sizeBytes = size,
                            durationMs = duration,
                            mimeType = mime,
                            dateModifiedSec = modified
                        )
                    )
                }
            }
        }
        return items
    }

    fun getFileInfo(context: Context, pathOrUri: String): FileEntry {
        val trimmed = pathOrUri.trim()
        if (trimmed.startsWith("content://")) {
            val uri = Uri.parse(trimmed)
            var displayName = uri.lastPathSegment ?: "media_item"
            var sizeBytes = 0L
            val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) displayName = c.getString(nIdx) ?: displayName
                    if (sIdx >= 0) sizeBytes = c.getLong(sIdx)
                }
            }
            return FileEntry(
                name = displayName,
                path = trimmed,
                isDirectory = false,
                sizeBytes = sizeBytes,
                lastModifiedMs = System.currentTimeMillis(),
                mimeType = mimeType,
                contentUri = trimmed
            )
        }

        val file = resolveConfinedFile(context, trimmed)
        if (!file.exists()) {
            throw IllegalArgumentException("File not found: ${file.path}")
        }
        return toFileEntry(file)
    }

    fun readTextFile(context: Context, path: String, maxBytes: Int = DEFAULT_MAX_TEXT_BYTES): TextFileSlice {
        val cap = maxBytes.coerceIn(256, DEFAULT_MAX_TEXT_BYTES)
        val file = resolveConfinedFile(context, path)
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("Text file not found: ${file.path}")
        }
        val totalSize = file.length()
        val buffer = ByteArray(minOf(totalSize, cap.toLong()).toInt())
        var bytesRead = 0
        FileInputStream(file).use { fis ->
            while (bytesRead < buffer.size) {
                val r = fis.read(buffer, bytesRead, buffer.size - bytesRead)
                if (r <= 0) break
                bytesRead += r
            }
        }

        // Guard against binary files (check NUL bytes in first 1 KB)
        val probeLen = minOf(bytesRead, 1024)
        for (i in 0 until probeLen) {
            if (buffer[i] == 0.toByte()) {
                throw IllegalArgumentException("Refusing to read binary file as text: ${file.name}")
            }
        }

        val text = String(buffer, 0, bytesRead, StandardCharsets.UTF_8)
        return TextFileSlice(
            path = file.path,
            sizeBytes = totalSize,
            bytesRead = bytesRead,
            truncated = totalSize > bytesRead.toLong(),
            content = text
        )
    }

    /**
     * Direct Android Intent shortcut: jumps straight into target apps like YouTube upload,
     * WhatsApp, Telegram, or Drive with the MediaStore content:// URI, skipping 4-6 slow UI clicks.
     */
    fun shareMediaToApp(
        context: Context,
        contentUri: String,
        mimeType: String,
        targetPackage: String?,
        title: String? = null,
        text: String? = null
    ): Boolean {
        val trimmedUri = contentUri.trim()
        if (!trimmedUri.startsWith("content://")) {
            throw IllegalArgumentException("share_media_to_app requires a MediaStore content:// URI")
        }
        val uri = Uri.parse(trimmedUri)
        val resolvedMime = mimeType.trim().ifEmpty {
            context.contentResolver.getType(uri) ?: "*/*"
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, uri)
            if (!title.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
            if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!targetPackage.isNullOrBlank()) {
                setPackage(targetPackage.trim())
            }
        }

        if (!targetPackage.isNullOrBlank()) {
            runCatching {
                context.grantUriPermission(
                    targetPackage.trim(),
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }

        val pm = context.packageManager
        val launchIntent = if (shareIntent.resolveActivity(pm) != null) {
            shareIntent
        } else {
            // Fall back to system chooser if the explicit target package didn't match an ACTION_SEND filter
            val generic = Intent(shareIntent).apply { setPackage(null) }
            Intent.createChooser(generic, title ?: "Share with app").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        context.startActivity(launchIntent)
        return true
    }

    private fun toFileEntry(file: File): FileEntry = FileEntry(
        name = file.name,
        path = file.path,
        isDirectory = file.isDirectory,
        sizeBytes = if (file.isDirectory) 0L else file.length(),
        lastModifiedMs = file.lastModified(),
        mimeType = if (file.isDirectory) "inode/directory" else guessMimeType(file.name)
    )

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun Cursor.safeString(index: Int): String? =
        if (index >= 0 && !isNull(index)) getString(index) else null

    private fun Cursor.safeLong(index: Int): Long =
        if (index >= 0 && !isNull(index)) getLong(index) else 0L
}
