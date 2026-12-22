package com.github.aar0u.quickhub.controller

import com.github.aar0u.quickhub.model.ApiResponse
import com.github.aar0u.quickhub.service.Loggable
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response

class TextController : Loggable, ControllerBase() {
    // Requests run on separate threads, so every access locks it.
    private val history = mutableListOf(historyEntry("Started"))

    private fun historyEntry(text: String): Map<String, Any> =
        mapOf("timestamp" to System.currentTimeMillis(), "text" to text)

    fun handleTextList(): Response =
        jsonResponse(ApiResponse("success", "Load successfully", synchronized(history) { history.toList() }))

    fun handleTextAdd(session: IHTTPSession): Response {
        val jsonObject = parseJsonBody(session)
        val text = jsonObject["text"] ?: ""

        if (text.isBlank()) return jsonResponse(ApiResponse("failed", "Field text is required"))
        if (text.length > 512 * 1024) return jsonResponse(ApiResponse("failed", "Field text is too long"))

        // Pad often carries passwords and codes, and the Android log is kept in a file that /log serves.
        log.info("Saved: ${text.length} chars")

        synchronized(history) {
            if (history.last()["text"] != text) history.add(historyEntry(text))
        }
        return jsonResponse(ApiResponse("success", "Saved successfully"))
    }
}
