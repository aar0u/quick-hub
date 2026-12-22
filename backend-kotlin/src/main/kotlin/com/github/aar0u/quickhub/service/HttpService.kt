package com.github.aar0u.quickhub.service

import com.github.aar0u.quickhub.controller.ControllerBase
import com.github.aar0u.quickhub.controller.FileController
import com.github.aar0u.quickhub.controller.TextController
import com.github.aar0u.quickhub.model.ApiResponse
import com.github.aar0u.quickhub.model.Config
import com.github.aar0u.quickhub.util.FileUtils
import com.github.aar0u.quickhub.util.NetworkUtils
import com.google.gson.Gson
import com.google.gson.JsonParseException
import fi.iki.elonen.NanoHTTPD
import org.slf4j.LoggerFactory
import java.io.File
import java.io.InputStream
import java.lang.Thread.sleep

class HttpService(private val config: Config, private val listener: CallBackListener? = null) :
    NanoHTTPD(config.host, config.port) {
    private val log = LoggerFactory.getLogger(HttpService::class.java)
    private val textController = TextController()
    private val fileController = FileController(config)
    private lateinit var httpsService: HttpsService

    interface CallBackListener {
        fun onFileReceived(file: File)
        fun openLog(): InputStream
    }

    private val routes = mapOf(
        "/" to { _ -> serveStaticFile("/pad.html") },
        "/log" to { _ -> serveLog() },
        "/text/list" to { _ -> textController.handleTextList() },
        "/text/add" to textController::handleTextAdd,
        "/file/list" to fileController::handleFileList,
        "/file/check" to fileController::handleFileCheck,
        "/file/add" to { session -> fileController.handleFileAdd(session, listener) },
    )

    init {
        File(config.workingDir).mkdirs()
    }

    override fun start() {
        try {
            super.start()
            log.info("Server started on ${config.host}:${config.port} from ${config.workingDir}")

            if (config.useHttps) {
                httpsService = HttpsService(config, this).start()
            }

            NetworkUtils.getIpAddresses().forEach { (name, addresses) ->
                addresses.forEach { address ->
                    log.info("$name: http://$address:${config.port}")
                    if (::httpsService.isInitialized && httpsService.isRunning()) {
                        log.info("$name: https://$address:${config.httpsPort}")
                    }
                    if (listener != null) log.info("Log: http://$address:${config.port}/log")
                }
            }
        } catch (e: Exception) {
            stop()
            // The caller must know: the Android app shows the server state, and the command line should exit.
            throw e
        }
    }

    override fun stop() {
        super.stop()
        while (super.isAlive()) {
            sleep(100)
        }
        log.info("Server stopped on port ${config.port}")
        if (::httpsService.isInitialized) {
            httpsService.stop()
        }
    }

    override fun serve(session: IHTTPSession): Response {
        // NanoHTTPD does not decode chunked bodies, so the handlers would see an empty request. The connection closes,
        // because the unread body would be parsed as the next request.
        if ("transfer-encoding" in session.headers) {
            log.warn("Rejected a chunked request to {}", session.uri)
            return errorResponse(Response.Status.BAD_REQUEST, "Chunked requests are not supported")
                .apply { closeConnection(true) }
        }
        return try {
            // Ensure UTF-8 encoding for all incoming requests
            val contentType = session.headers["content-type"]?.let {
                if (!it.contains("charset")) "$it; charset=UTF-8" else it
            } ?: "text/plain; charset=UTF-8"

            session.headers["content-type"] = contentType

            // First try exact matches
            routes[session.uri]?.invoke(session)
                // Then try file get handler
                ?: if (session.uri.startsWith("/file/")) {
                    fileController.handleFileRequest(session)
                } else {
                    serveStaticFile(session.uri)
                }
        } catch (e: JsonParseException) {
            log.warn("Malformed JSON in a request", e)
            errorResponse(Response.Status.BAD_REQUEST, ControllerBase.INVALID_REQUEST)
        } catch (e: Exception) {
            log.error("Error handling request: ${e.message}", e)
            errorResponse(Response.Status.INTERNAL_ERROR, "Internal server error")
        }
    }

    private fun errorResponse(status: Response.Status, message: String): Response =
        newFixedLengthResponse(status, ControllerBase.MIME_JSON, Gson().toJson(ApiResponse("failed", message)))

    // Compressed responses lose their Content-Length, and a compressed byte range would run to the end of the file.
    override fun useGzipWhenAccepted(r: Response): Boolean = false

    // Only the Android app has a log file. The other backends log to the terminal.
    private fun serveLog(): Response =
        listener?.openLog()?.let { streamResponse("text/plain; charset=utf-8", it) } ?: notFound()

    private fun streamResponse(contentType: String, input: InputStream): Response =
        newFixedLengthResponse(Response.Status.OK, contentType, input, input.available().toLong())

    private fun notFound(): Response =
        newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "404 Not Found")

    private fun serveStaticFile(path: String): Response {
        // ".." segments could read any file on the machine.
        val inputStream = if (path.split('/', '\\').contains("..")) {
            null
        } else {
            // Try to load from classpath (inside JAR) first
            javaClass.getResourceAsStream("/${config.staticDir}$path")
                ?: File("../${config.staticDir}$path").takeIf { it.isFile }?.inputStream()
        }

        if (inputStream == null) {
            log.info("Not static file: {}", path)
            return notFound()
        }
        return streamResponse(FileUtils.mimeType(path), inputStream)
    }
}
