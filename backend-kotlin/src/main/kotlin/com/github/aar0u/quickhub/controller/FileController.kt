package com.github.aar0u.quickhub.controller

import com.github.aar0u.quickhub.model.ApiResponse
import com.github.aar0u.quickhub.model.Config
import com.github.aar0u.quickhub.model.FileInfo
import com.github.aar0u.quickhub.service.HttpService
import com.github.aar0u.quickhub.service.Loggable
import com.github.aar0u.quickhub.util.FileUtils
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.newFixedLengthResponse
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

// tradeoff: caps the scan of a large tree without images; one buried past the limit counts as not found.
private const val MAX_COVER_DIRS = 2000

private const val MAX_UPLOAD_SIZE = 8L * 1024 * 1024 * 1024

// Everything before the file content is held in memory, so its size needs a limit.
private const val MAX_PART_HEADER_SIZE = 64 * 1024

// Its message is written for the client. Messages of other exceptions can contain server paths and go only to the log.
private class UploadException(override val message: String) : IOException(message)

class FileController(private val config: Config) : Loggable, ControllerBase() {
    // File at a path sent by a client, or null when it is malformed or ".." segments lead out of the shared folder.
    private fun resolveShared(vararg parts: String): File? {
        if (parts.any { '\u0000' in it }) {
            log.warn("Rejected a malformed path")
            return null
        }
        val root = File(config.workingDir).absoluteFile.normalize()
        // Joined as text, because File.resolve would let an absolute part replace the root.
        val path = File("$root/${parts.joinToString("/")}").normalize()
        if (path.startsWith(root)) return path
        log.warn("Rejected a path outside the shared folder: {}", path)
        return null
    }

    fun handleFileList(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val jsonObject = parseJsonBody(session)
        val dirname = jsonObject["dirname"] ?: ""
        val coverExtensions = (jsonObject["coverExtensions"] ?: "").split(",").filter { it.isNotEmpty() }
        val fullPath = resolveShared(dirname) ?: return jsonResponse(ApiResponse("failed", INVALID_REQUEST))
        log.info("Listing {}", fullPath)

        val fileInfos = mutableListOf<FileInfo>()
        if (FileUtils.normalizePath(fullPath.absolutePath) != config.workingDir) {
            fileInfos.add(
                FileInfo(
                    name = "..",
                    path = FileUtils.trimFromBeginning(fullPath.parent ?: config.workingDir, config.workingDir),
                    type = "directory",
                ),
            )
        }

        val data = mapOf(
            "folder" to FileUtils.trimFromBeginning(fullPath.absolutePath, config.workingDir),
            "files" to fileInfos,
        )
        val files = fullPath.listFiles() ?: return jsonResponse(ApiResponse("failed", "Error listing files", data))

        // exists() is false for a broken symlink.
        files.filter { !it.name.startsWith(".") && it.exists() }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }).forEach { file ->
                fileInfos.add(
                    FileInfo(
                        name = file.name,
                        path = FileUtils.trimFromBeginning(file.absolutePath, config.workingDir),
                        type = if (file.isDirectory) "directory" else "file",
                        size = if (file.isDirectory) null else file.length(),
                        uploadTime = FileUtils.formatDateTime(file.lastModified()),
                        cover = if (file.isDirectory && coverExtensions.isNotEmpty()) {
                            findCover(file, coverExtensions)
                        } else {
                            null
                        },
                    ),
                )
            }

        return jsonResponse(ApiResponse("success", "Files listed successfully", data))
    }

    // Path of the image nearest to the top of a folder tree, or null. Does not follow symlinked folders, which can loop.
    private fun findCover(root: File, extensions: List<String>): String? {
        val queue = mutableListOf(root)
        var index = 0
        while (index < queue.size && index < MAX_COVER_DIRS) {
            val visible = queue[index++].listFiles().orEmpty()
                .filter { !it.name.startsWith(".") }
                .sortedBy { it.name.lowercase() }
            val image = visible.find { ".${it.extension.lowercase()}" in extensions && !it.isDirectory }
            if (image != null) return FileUtils.trimFromBeginning(image.absolutePath, config.workingDir)
            queue.addAll(visible.filter { it.isDirectory && !FileUtils.isSymlink(it) })
        }
        return null
    }

    fun handleFileCheck(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val jsonObject = parseJsonBody(session)
        val filename = jsonObject["filename"] ?: ""
        val dirname = jsonObject["dirname"] ?: ""

        if (filename.isBlank()) {
            return jsonResponse(ApiResponse("failed", "No filename provided"))
        }

        val file = resolveShared(dirname, filename) ?: return jsonResponse(ApiResponse("failed", INVALID_REQUEST))
        if (file.exists()) {
            log.info(
                """
                Already exists:
                $file
                """.trimIndent(),
            )
            val message = if (file.isDirectory) "A folder with this name already exists" else "File already exists"
            return jsonResponse(ApiResponse("failed", message, mapOf("canOverwrite" to file.isFile)))
        }

        return jsonResponse(ApiResponse("success", "File can be uploaded"))
    }

    fun handleFileAdd(
        session: NanoHTTPD.IHTTPSession,
        listener: HttpService.CallBackListener? = null,
    ): NanoHTTPD.Response {
        val metadata = session.headers["x-file-metadata"]?.let { metadataStr ->
            runCatching { parseFields(URLDecoder.decode(metadataStr, StandardCharsets.UTF_8.name())) }.getOrNull()
        } ?: run {
            log.warn("x-file-metadata is null or failed to decode")
            emptyMap()
        }

        val filename = File(metadata["filename"] ?: "").name
        if (filename.isBlank()) return rejectUpload(session, "No filename provided in X-File-Metadata")
        if (session.contentLength > MAX_UPLOAD_SIZE) return rejectUpload(session, "File is too large")

        val targetFile = resolveShared(metadata["dirname"] ?: "", filename)
            ?: return rejectUpload(session, INVALID_REQUEST)
        val overwrite = metadata["overwrite"] == "true"
        uploadRejection(targetFile, overwrite)?.let { return rejectUpload(session, it) }
        // Moving over a symlink would replace the link and leave the file it points to unchanged.
        val realFile = if (targetFile.exists()) targetFile.canonicalFile else targetFile
        realFile.parentFile.mkdirs()

        // Written beside the target and moved when complete, so an interrupted upload leaves the old file intact.
        val tempFile = try {
            FileUtils.createTempFileFor(realFile)
        } catch (e: IOException) {
            log.error("Failed to create a file in ${realFile.parent}", e)
            return rejectUpload(session, uploadError(e))
        }

        try {
            saveMultipartFile(session, tempFile, targetFile.name)
            uploadRejection(targetFile, overwrite)?.let { throw UploadException(it) }
            FileUtils.replaceFile(tempFile, realFile)

            printProgress(targetFile.name, 100, final = true)
            val size = targetFile.length()
            log.info(
                """
                Upload completed:
                - File: ${targetFile.absolutePath}
                - Size: ${FileUtils.formatFileSize(size)} (${String.format("%,d", size)} bytes)
                - MIME type: ${FileUtils.mimeType(filename)}
                """.trimIndent(),
            )
        } catch (e: Exception) {
            log.error("Failed to handle file", e)
            return jsonResponse(ApiResponse("failed", uploadError(e)))
        } finally {
            tempFile.delete()
        }

        // The file is saved by now, so a failure here must not be reported as a failed upload.
        runCatching { listener?.onFileReceived(targetFile) }.onFailure { log.error("File listener failed", it) }

        return jsonResponse(ApiResponse("success", "File uploaded"))
    }

    private fun uploadError(e: Exception): String = when {
        e is UploadException -> e.message
        // Java has no error code for a full disk, only the text from the system (Linux and Android, then Windows).
        listOf("No space left", "not enough space").any { e.message.orEmpty().contains(it) } -> "Not enough space"
        else -> "Failed to save the file"
    }

    // Reason an upload may not be saved at the target, or null.
    private fun uploadRejection(target: File, overwrite: Boolean): String? = when {
        !target.exists() -> null
        !target.isFile -> "A folder with this name already exists"
        !overwrite -> "File already exists. Set \"overwrite\": true in the metadata to replace it"
        // The final move would replace a read-only file without complaint.
        !target.canWrite() -> "File is read-only"
        else -> null
    }

    private fun rejectUpload(session: NanoHTTPD.IHTTPSession, message: String): NanoHTTPD.Response {
        discardBody(session, session.contentLength)
        return jsonResponse(ApiResponse("failed", message))
    }

    fun handleFileRequest(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val filename = session.uri.removePrefix("/file/")
        val file = resolveShared(filename)
        val rangeHeader = session.headers["range"]
        log.info("Get file: $filename ${rangeHeader?.let { "($it)" } ?: ""}")

        // Hidden names are not served.
        if (file == null || !file.isFile || filename.split('/', '\\').any { it.startsWith(".") }) {
            return newFixedLengthResponse(
                NanoHTTPD.Response.Status.NOT_FOUND,
                NanoHTTPD.MIME_PLAINTEXT,
                "File not found",
            )
        }

        val length = file.length()
        val range = rangeHeader?.let { parseRange(it, length) }
        if (range != null && range.isEmpty()) {
            return newFixedLengthResponse(
                NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE,
                NanoHTTPD.MIME_PLAINTEXT,
                "Range not satisfiable",
            ).apply { addHeader(HEADER_CONTENT_RANGE, "bytes */$length") }
        }

        val start = range?.first ?: 0
        val end = range?.last ?: (length - 1)
        val status = if (range == null) NanoHTTPD.Response.Status.OK else NanoHTTPD.Response.Status.PARTIAL_CONTENT
        val input = file.inputStream().apply { channel.position(start) }
        return newFixedLengthResponse(status, FileUtils.mimeType(file.name), input, end - start + 1).apply {
            addHeader("Accept-Ranges", "bytes")
            if (range != null) addHeader(HEADER_CONTENT_RANGE, "bytes $start-$end/$length")
        }
    }

    // Requested bytes, empty when they lie outside the file. Null for multiple or malformed ranges, which get the
    // whole file.
    private fun parseRange(header: String, length: Long): LongRange? {
        val (first, last) = Regex("""bytes=(\d*)-(\d*)""").matchEntire(header.trim())?.destructured ?: return null
        if (first.isEmpty()) {
            val suffixLength = last.toLongOrNull() ?: return null
            return maxOf(0, length - suffixLength) until length
        }
        val start = first.toLongOrNull() ?: return null
        return start..minOf(last.toLongOrNull() ?: Long.MAX_VALUE, length - 1)
    }

    // In-place progress line only on an interactive terminal (System.console() is null on Android and when piped).
    // `final` ends the line so a 100% record stays even when a small file arrives in one chunk.
    private fun printProgress(name: String, percent: Int, final: Boolean = false) {
        if (System.console() == null) return
        val room = maxOf(8, (System.getenv("COLUMNS")?.toIntOrNull() ?: 80) - 10)
        val label = if (name.length > room) "…" + name.takeLast(room - 1) else name
        print("\r$label: $percent%   ${if (final) "\n" else ""}")
        System.out.flush()
    }

    // Writes the file part of the request to `output`. Throws unless the whole part arrived.
    private fun saveMultipartFile(session: NanoHTTPD.IHTTPSession, output: File, displayName: String) {
        val contentLength = session.contentLength
        val boundary = session.headers["content-type"]
            ?.let { Regex("boundary=([^;]+)").find(it)?.groupValues?.get(1)?.trim(' ', '"') }
        if (boundary == null) {
            discardBody(session, contentLength)
            throw UploadException(INVALID_REQUEST)
        }
        val delimiter = "\r\n--$boundary"

        var bytesReadTotal = 0L
        var fileStarted = false
        var fileComplete = false
        var lastPercent = -1

        val buffer = ByteArray(8192) // 8KB buffer
        var leftover = ByteArray(0)

        output.outputStream().use { fileOutput ->
            while (bytesReadTotal < contentLength) {
                val toRead = minOf(buffer.size.toLong(), contentLength - bytesReadTotal).toInt()
                val bytesRead = session.inputStream.read(buffer, 0, toRead)
                if (bytesRead == -1) break
                bytesReadTotal += bytesRead

                val chunk = leftover + buffer.copyOf(bytesRead)

                // IMPORTANT: Use ISO_8859_1 for decoding to preserve byte-to-char position alignment.
                // Using UTF-8 may break position calculations due to multibyte characters, causing file write errors.
                val chunkStr = String(chunk, StandardCharsets.ISO_8859_1)

                var contentStart = 0
                if (!fileStarted) {
                    val fileHeader =
                        Regex("""filename="([^"]+)".*?\r\n\r\n""", RegexOption.DOT_MATCHES_ALL).find(chunkStr)
                    if (fileHeader == null) {
                        if (chunk.size > MAX_PART_HEADER_SIZE) {
                            discardBody(session, contentLength - bytesReadTotal)
                            break
                        }
                        leftover = chunk
                        continue
                    }
                    contentStart = fileHeader.range.last + 1
                    fileStarted = true
                    log.info("Upload started: $displayName")
                }

                val percent = (bytesReadTotal * 100 / contentLength).toInt()
                if (percent != lastPercent) {
                    lastPercent = percent
                    printProgress(displayName, percent)
                }

                val delimiterStart = chunkStr.indexOf(delimiter, contentStart)
                fileComplete = delimiterStart >= 0
                // The tail may be the start of a delimiter split across two reads, so it waits for the next one.
                val contentEnd =
                    if (fileComplete) delimiterStart else maxOf(contentStart, chunk.size - delimiter.length + 1)
                try {
                    fileOutput.write(chunk, contentStart, contentEnd - contentStart)
                } catch (e: IOException) {
                    // Typically a full disk.
                    discardBody(session, contentLength - bytesReadTotal)
                    throw e
                }
                if (fileComplete) {
                    discardBody(session, contentLength - bytesReadTotal)
                    break
                }
                leftover = chunk.copyOfRange(contentEnd, chunk.size)
            }
        }
        if (!fileComplete) throw UploadException("Upload ended before the file was complete")
    }
}
