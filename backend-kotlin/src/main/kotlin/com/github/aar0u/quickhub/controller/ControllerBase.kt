package com.github.aar0u.quickhub.controller

import com.github.aar0u.quickhub.model.ApiResponse
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.google.gson.reflect.TypeToken
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

abstract class ControllerBase {
    protected val gson: Gson = GsonBuilder().create()

    companion object {
        const val HEADER_CONTENT_RANGE = "Content-Range"
        const val MIME_JSON = "application/json; charset=utf-8"

        // Vague on purpose, so a probing client does not learn which check it hit. The log has the reason.
        const val INVALID_REQUEST = "Invalid request"

        // The same limit as the Node backend.
        private const val MAX_JSON_SIZE = 4 * 1024 * 1024
    }

    protected fun jsonResponse(body: ApiResponse): NanoHTTPD.Response {
        val status =
            if (body.status == "success") NanoHTTPD.Response.Status.OK else NanoHTTPD.Response.Status.BAD_REQUEST
        return NanoHTTPD.newFixedLengthResponse(status, MIME_JSON, gson.toJson(body))
    }

    protected val NanoHTTPD.IHTTPSession.contentLength: Long
        get() = headers["content-length"]?.toLongOrNull() ?: 0L

    // Null for an empty document or a JSON null.
    protected fun parseFields(json: String): Map<String, String>? =
        gson.fromJson(json, object : TypeToken<Map<String, String>>() {}.type)

    protected fun parseJsonBody(session: NanoHTTPD.IHTTPSession): Map<String, String> {
        val declaredLength = session.contentLength
        if (declaredLength <= 0) {
            return emptyMap()
        }
        // The buffer below is allocated up front, so an unchecked length could exhaust the heap and end the app.
        if (declaredLength > MAX_JSON_SIZE) {
            discardBody(session, declaredLength)
            throw JsonParseException("JSON body of $declaredLength bytes is too large")
        }
        val contentLength = declaredLength.toInt()

        val charset = resolveCharset(session.headers["content-type"])
        val output = ByteArrayOutputStream(contentLength)
        val buffer = ByteArray(8192)
        var totalRead = 0

        while (totalRead < contentLength) {
            val toRead = minOf(buffer.size, contentLength - totalRead)
            val read = session.inputStream.read(buffer, 0, toRead)
            if (read <= 0) {
                break
            }
            output.write(buffer, 0, read)
            totalRead += read
        }

        return parseFields(output.toByteArray().toString(charset)) ?: emptyMap()
    }

    // A browser reports a network error instead of the response unless its whole body is read, and NanoHTTPD
    // would parse the unread part as the next request.
    protected fun discardBody(session: NanoHTTPD.IHTTPSession, length: Long) {
        val buffer = ByteArray(8192)
        var remaining = length
        while (remaining > 0) {
            val read = session.inputStream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) break
            remaining -= read
        }
    }

    private fun resolveCharset(contentType: String?): Charset {
        val value = contentType
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim('"', '\'', ' ')

        return runCatching { Charset.forName(value) }.getOrDefault(StandardCharsets.UTF_8)
    }
}
