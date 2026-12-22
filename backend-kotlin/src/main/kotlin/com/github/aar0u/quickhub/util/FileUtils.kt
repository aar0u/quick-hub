package com.github.aar0u.quickhub.util

import java.io.File
import java.io.IOException
import java.net.URLConnection
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The Android app supports API 21, so this module must not rely on java.nio.file or java.time (API 26).
object FileUtils {
    // Local time as "yyyy-MM-dd HH:mm:ss"
    fun formatDateTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

    fun isSymlink(file: File): Boolean = try {
        file.canonicalFile != File(file.absoluteFile.parentFile.canonicalFile, file.name)
    } catch (_: IOException) {
        true
    }

    // Empty file beside `target`. When `target` exists it gets the same permissions, before any content is written,
    // so replacing a private file never exposes the new content.
    fun createTempFileFor(target: File): File {
        val temp = File.createTempFile("upload-", ".part", target.parentFile)
        try {
            if (target.exists()) copyPermissions(target, temp)
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
        return temp
    }

    // java.io.File cannot read group and other permissions, so this is the one place that uses java.nio.file.
    private fun copyPermissions(from: File, to: File) {
        try {
            val permissions = Files.getPosixFilePermissions(from.toPath())
            // Skipped when equal, because file systems with fixed permissions can refuse any change.
            if (permissions != Files.getPosixFilePermissions(to.toPath())) {
                Files.setPosixFilePermissions(to.toPath(), permissions)
            }
        } catch (_: UnsupportedOperationException) {
            // Windows has no such permissions.
        } catch (_: LinkageError) {
            // Android before API 26 has no java.nio.file. Its shared storage has fixed permissions.
        }
    }

    // Moves `source` over `target`, both in the same folder.
    fun replaceFile(source: File, target: File) {
        if (source.renameTo(target)) return
        // Windows does not rename over an existing file, so the old one steps aside until the new one is in place.
        val old = File(source.path + ".old")
        if (target.renameTo(old)) {
            if (source.renameTo(target)) {
                old.delete()
                return
            }
            old.renameTo(target)
        }
        throw IOException("Could not move $source to $target")
    }

    // Forward slashes only, none repeated or trailing. A trailing dot stays, because it can be part of a name.
    fun normalizePath(path: String): String {
        val normalized = path.replace("\\", "/").replace(Regex("/+"), "/")
        return if (normalized == "/") normalized else normalized.removeSuffix("/")
    }

    fun trimFromBeginning(
        path: String,
        prefix: String,
    ): String {
        // Normalize both paths to ensure consistent separators
        val normalizedPath = normalizePath(path)
        val normalizedPrefix = normalizePath(prefix)

        val trimmed = normalizedPath.removePrefix(normalizedPrefix)
        return trimmed.removePrefix("/").removePrefix("\\")
    }

    // The platform's own table varies. Android's has no entry for .js, so scripts were served as octet-stream
    // and the browser refused to run them as modules. These types are fixed here.
    private val mimeTypes = mapOf(
        "html" to "text/html",
        "css" to "text/css",
        "js" to "text/javascript",
        "mjs" to "text/javascript",
        "json" to "application/json",
        "svg" to "image/svg+xml",
        "ico" to "image/x-icon",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "avif" to "image/avif",
        "heic" to "image/heic",
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg",
        "pdf" to "application/pdf",
        "epub" to "application/epub+zip",
        "apk" to "application/vnd.android.package-archive",
        "txt" to "text/plain",
    )

    fun mimeType(path: String): String {
        val extension = path.substringAfterLast('.', "").lowercase()
        val type = mimeTypes[extension]
            // Only the extension is passed on, because the lookup cuts names at "#".
            ?: URLConnection.guessContentTypeFromName("file.$extension")
            ?: "application/octet-stream"
        return if (type.startsWith("text/") || type == "application/json") "$type; charset=utf-8" else type
    }

    fun formatFileSize(size: Long): String {
        if (size == 0L) return "0 B"

        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val i = Math.floor(Math.log(size.toDouble()) / Math.log(1024.0)).toInt()

        return String.format("%.2f %s", size / Math.pow(1024.0, i.toDouble()), units[i])
    }
}
