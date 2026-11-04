package com.github.aar0u.quickhub.util

import java.nio.file.Files
import java.nio.file.Paths

object FileUtils {
    fun normalizePath(path: String): String {
        // Convert all backslashes to forward slashes for consistency
        var normalized = path.replace("\\", "/")

        // Replace multiple consecutive slashes with a single slash
        normalized = normalized.replace(Regex("/+"), "/")

        // Remove any trailing slash or dot (current directory)
        while ((normalized.endsWith("/") || normalized.endsWith(".")) && normalized != "/" && normalized != ".") {
            normalized = normalized.dropLast(1)
        }

        return normalized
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

    // Files.probeContentType depends on the OS mime table. Android's has no entry for .js, so scripts were
    // served as octet-stream and the browser refused to run them as modules. These types are fixed here.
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
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "mp3" to "audio/mpeg",
        "pdf" to "application/pdf",
        "txt" to "text/plain",
    )

    fun mimeType(path: String): String =
        mimeTypes[path.substringAfterLast('.', "").lowercase()]
            ?: runCatching { Files.probeContentType(Paths.get(path)) }.getOrNull()
            ?: "application/octet-stream"

    fun formatFileSize(size: Long): String {
        if (size == 0L) return "0 B"

        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val i = Math.floor(Math.log(size.toDouble()) / Math.log(1024.0)).toInt()

        return String.format("%.2f %s", size / Math.pow(1024.0, i.toDouble()), units[i])
    }
}
