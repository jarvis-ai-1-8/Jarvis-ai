package ai.skydive.agent.capabilities

import android.content.Context
import android.media.MediaScannerConnection
import ai.skydive.agent.agent.MediaAndFileHub
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

data class FileOpResult(
    val ok: Boolean,
    val path: String,
    val detail: String,
    val trashName: String? = null
)

data class TrashedFileItem(
    val trashName: String,
    val originalPath: String,
    val sizeBytes: Long,
    val trashedAtMs: Long
)

/**
 * Full confined File Manager (create_folder, copy_file, move_file, rename_file, soft/hard delete,
 * restore_trashed_file, list_trash) strictly bounded to user storage roots.
 *
 * Soft-Delete Protection: `delete_file` moves files into `<storage>/.skydive_trash/` by default
 * with a `.meta` sidecar recording the original path so every delete is reversible unless
 * `permanent = true` AND `confirmed = true`.
 */
object FileOpsHub {

    private const val TRASH_DIR_NAME = ".skydive_trash"
    private val json = Json { ignoreUnknownKeys = true }

    private fun trashDir(context: Context): File {
        val root = MediaAndFileHub.resolveConfinedFile(context, null)
        val primary = File(root, TRASH_DIR_NAME)
        if (primary.exists() || primary.mkdirs()) return primary
        val fallback = File(context.filesDir, TRASH_DIR_NAME)
        if (!fallback.exists()) fallback.mkdirs()
        return fallback
    }

    fun createFolder(context: Context, path: String): FileOpResult {
        val target = MediaAndFileHub.resolveConfinedFile(context, path)
        if (target.exists()) {
            return if (target.isDirectory) {
                FileOpResult(true, target.path, "Folder '${target.name}' is already there.")
            } else {
                throw IllegalArgumentException("A file with that name already exists.")
            }
        }
        val created = target.mkdirs()
        if (!created) {
            throw IOException(
                "Android scoped storage blocked creating '${target.name}' at '${target.parent ?: "/"}'. Try inside 'Documents/' or 'Download/' or Skydive's app folder."
            )
        }
        return FileOpResult(true, target.path, "Created folder '${target.name}'.")
    }

    fun copyFile(
        context: Context,
        sourcePath: String,
        destinationPath: String,
        overwrite: Boolean,
        confirmed: Boolean
    ): FileOpResult {
        val src = MediaAndFileHub.resolveConfinedFile(context, sourcePath)
        if (!src.exists()) throw IllegalArgumentException("Couldn't find source '${src.name}'.")
        var dst = MediaAndFileHub.resolveConfinedFile(context, destinationPath)
        if (dst.exists() && dst.isDirectory) {
            dst = MediaAndFileHub.resolveConfinedFile(context, File(dst, src.name).path)
        }
        if (dst.exists()) {
            if (!overwrite) {
                throw IllegalArgumentException("'${dst.name}' already exists at the destination.")
            }
            if (!confirmed) {
                throw SecurityException("Confirmation required before overwriting '${dst.name}'.")
            }
        }
        if (src.isDirectory) {
            val srcPath = src.canonicalPath
            val dstPath = dst.canonicalPath
            if (dstPath == srcPath || dstPath.startsWith(srcPath + File.separator)) {
                throw IllegalArgumentException("Cannot copy or move a folder inside itself.")
            }
        }
        dst.parentFile?.mkdirs()
        if (src.isDirectory) {
            src.copyRecursively(dst, overwrite = overwrite)
        } else {
            src.copyTo(dst, overwrite = overwrite)
        }
        scanPath(context, dst)
        return FileOpResult(true, dst.path, "Copied '${src.name}' to '${dst.parentFile?.name ?: "storage"}'.")
    }

    fun moveFile(
        context: Context,
        sourcePath: String,
        destinationPath: String,
        overwrite: Boolean,
        confirmed: Boolean
    ): FileOpResult {
        val src = MediaAndFileHub.resolveConfinedFile(context, sourcePath)
        if (!src.exists()) throw IllegalArgumentException("Couldn't find '${src.name}'.")
        var dst = MediaAndFileHub.resolveConfinedFile(context, destinationPath)
        if (dst.exists() && dst.isDirectory) {
            dst = MediaAndFileHub.resolveConfinedFile(context, File(dst, src.name).path)
        }
        if (dst.exists()) {
            if (!overwrite) {
                throw IllegalArgumentException("'${dst.name}' already exists at the destination.")
            }
            if (!confirmed) {
                throw SecurityException("Confirmation required before replacing '${dst.name}'.")
            }
            dst.deleteRecursively()
        }
        if (src.isDirectory) {
            val srcPath = src.canonicalPath
            val dstPath = dst.canonicalPath
            if (dstPath == srcPath || dstPath.startsWith(srcPath + File.separator)) {
                throw IllegalArgumentException("Cannot copy or move a folder inside itself.")
            }
        }
        dst.parentFile?.mkdirs()
        val moved = src.renameTo(dst)
        if (!moved) {
            if (src.isDirectory) src.copyRecursively(dst, overwrite = true) else src.copyTo(dst, overwrite = true)
            src.deleteRecursively()
        }
        scanPath(context, src)
        scanPath(context, dst)
        return FileOpResult(true, dst.path, "Moved '${src.name}' to '${dst.parentFile?.name ?: "storage"}'.")
    }

    fun renameFile(
        context: Context,
        path: String,
        newName: String,
        overwrite: Boolean,
        confirmed: Boolean
    ): FileOpResult {
        val cleanName = newName.trim()
        if (cleanName.isEmpty() || cleanName.contains('/') || cleanName.contains('\\') || cleanName == ".." || cleanName == ".") {
            throw IllegalArgumentException("Please pick a simple filename without slashes.")
        }
        val src = MediaAndFileHub.resolveConfinedFile(context, path)
        if (!src.exists()) throw IllegalArgumentException("Couldn't find '${src.name}'.")
        val parent = src.parentFile ?: throw IllegalArgumentException("Cannot rename storage root.")
        val dst = MediaAndFileHub.resolveConfinedFile(context, File(parent, cleanName).path)
        if (dst.exists()) {
            if (!overwrite) throw IllegalArgumentException("'$cleanName' already exists in this folder.")
            if (!confirmed) throw SecurityException("Confirmation required before overwriting '$cleanName'.")
            dst.deleteRecursively()
        }
        if (!src.renameTo(dst)) {
            throw IOException("Couldn't rename '${src.name}' to '$cleanName'.")
        }
        scanPath(context, src)
        scanPath(context, dst)
        return FileOpResult(true, dst.path, "Renamed '${src.name}' to '$cleanName'.")
    }

    /**
     * Deletes a file safely. Caller MUST enforce confirmed = true before invoking.
     * When [permanent] is false (default), moves the file to `<storage>/.skydive_trash/`
     * with original path metadata so it can be restored anytime via [restoreTrashedFile].
     */
    fun deleteFile(
        context: Context,
        path: String,
        permanent: Boolean,
        confirmed: Boolean
    ): FileOpResult {
        if (!confirmed) {
            throw SecurityException("Please confirm before deleting this file.")
        }
        val target = MediaAndFileHub.resolveConfinedFile(context, path)
        if (!target.exists()) throw IllegalArgumentException("Couldn't find '${target.name}'.")

        val root = MediaAndFileHub.resolveConfinedFile(context, null)
        if (target.canonicalFile == root.canonicalFile) {
            throw SecurityException("Cannot delete the main storage folder.")
        }

        if (permanent) {
            val deleted = target.deleteRecursively()
            if (!deleted) throw IOException("Couldn't permanently delete '${target.name}'.")
            scanPath(context, target)
            return FileOpResult(true, target.path, "Permanently deleted '${target.name}'.")
        }

        val trash = trashDir(context)
        val ts = System.currentTimeMillis()
        val trashName = "${ts}_${target.name}"
        val trashedFile = File(trash, trashName)
        val moved = target.renameTo(trashedFile)
        if (!moved) {
            if (target.isDirectory) target.copyRecursively(trashedFile, overwrite = true) else target.copyTo(trashedFile, overwrite = true)
            target.deleteRecursively()
        }

        val metaFile = File(trash, "$trashName.meta")
        val metaJson = buildJsonObject {
            put("original_path", target.path)
            put("trashed_at_ms", ts)
            put("name", target.name)
        }
        runCatching { metaFile.writeText(json.encodeToString(metaJson)) }
        scanPath(context, target)

        return FileOpResult(
            ok = true,
            path = trashedFile.path,
            detail = "Moved '${target.name}' to Skydive Trash (you can restore it anytime).",
            trashName = trashName
        )
    }

    fun listTrash(context: Context): List<TrashedFileItem> {
        val trash = trashDir(context)
        val files = trash.listFiles() ?: return emptyList()
        return files
            .filter { !it.name.endsWith(".meta") }
            .sortedByDescending { it.lastModified() }
            .map { file ->
                val metaFile = File(trash, "${file.name}.meta")
                var originalPath = file.name.substringAfter('_', file.name)
                var trashedAt = file.lastModified()
                if (metaFile.exists()) {
                    runCatching {
                        val obj = json.parseToJsonElement(metaFile.readText()).jsonObject
                        obj["original_path"]?.jsonPrimitive?.contentOrNull?.let { originalPath = it }
                        obj["trashed_at_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { trashedAt = it }
                    }
                }
                TrashedFileItem(
                    trashName = file.name,
                    originalPath = originalPath,
                    sizeBytes = if (file.isDirectory) 0L else file.length(),
                    trashedAtMs = trashedAt
                )
            }
    }

    fun restoreTrashedFile(context: Context, trashName: String): FileOpResult {
        val clean = trashName.trim()
        if (clean.isEmpty() || clean.contains('/') || clean.contains('\\') || clean.contains("..")) {
            throw IllegalArgumentException("Invalid trash item name.")
        }
        val trash = trashDir(context)
        val trashedFile = File(trash, clean)
        if (!trashedFile.exists()) {
            throw IllegalArgumentException("Couldn't find '$clean' in Skydive Trash.")
        }

        val metaFile = File(trash, "$clean.meta")
        val defaultName = clean.substringAfter('_', clean)
        var restorePath = File(MediaAndFileHub.resolveConfinedFile(context, null), defaultName).path
        if (metaFile.exists()) {
            runCatching {
                val obj = json.parseToJsonElement(metaFile.readText()).jsonObject
                obj["original_path"]?.jsonPrimitive?.contentOrNull?.let { restorePath = it }
            }
        }

        val dst = MediaAndFileHub.resolveConfinedFile(context, restorePath)
        if (dst.exists()) {
            throw IllegalStateException("Cannot restore '${dst.name}' because a file already exists at that path.")
        }
        dst.parentFile?.mkdirs()
        val moved = trashedFile.renameTo(dst)
        if (!moved) {
            val copied = if (trashedFile.isDirectory) trashedFile.copyRecursively(dst, overwrite = false) else { trashedFile.copyTo(dst, overwrite = false); true }
            if (!copied || !trashedFile.deleteRecursively()) {
                throw IllegalStateException("Couldn't complete cross-storage restore for '${dst.name}'.")
            }
        }
        runCatching { metaFile.delete() }
        scanPath(context, dst)

        return FileOpResult(true, dst.path, "Restored '${dst.name}' back to its folder.")
    }

    private fun scanPath(context: Context, file: File) {
        runCatching {
            MediaScannerConnection.scanFile(context.applicationContext, arrayOf(file.path), null, null)
        }
    }
}
