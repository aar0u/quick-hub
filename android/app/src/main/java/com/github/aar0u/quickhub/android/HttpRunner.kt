package com.github.aar0u.quickhub.android

import android.os.Handler
import android.os.Looper
import android.util.Log as AndroidLog
import com.github.aar0u.quickhub.model.Config
import com.github.aar0u.quickhub.service.HttpService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object HttpRunner {
    @Volatile
    var isServerRunning = false
        private set
    @Volatile
    var isBusy = false

    // Set by ServerService so it can end itself when the server stops for any reason.
    @Volatile
    var onServerStopped: (() -> Unit)? = null

    private var httpService: HttpService? = null
    private var serverCoroutine: Job? = null
    private val serverScope =
        CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, exception ->
            isBusy = false
            try {
                Log.e("ServerScope", "Coroutine error $exception")
            } catch (logException: Exception) {
                AndroidLog.e("ServerScope", "Failed to log server error", logException)
            } finally {
                notifyServerState()
                if (!isServerRunning) onServerStopped?.invoke()
            }
        })

    fun startServer(config: Config, listener: HttpService.CallBackListener) {
        serverCoroutine?.cancel()
        serverCoroutine = serverScope.launch {
            httpService = HttpService(config, listener)
            httpService?.start()
            delay(500)
            isServerRunning = true
            isBusy = false
            notifyServerState()
        }
    }

    fun stopServer() {
        serverCoroutine?.cancel()
        serverCoroutine = serverScope.launch {
            httpService?.stop()
            httpService = null
            isServerRunning = false
            isBusy = false
            notifyServerState()
            onServerStopped?.invoke()
        }
    }

    private fun notifyServerState() {
        Handler(Looper.getMainLooper()).post {
            Log.webView?.evaluateJavascript("onServerStateChanged($isServerRunning, $isBusy)", null)
        }
    }
}
