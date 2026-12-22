package com.github.aar0u.quickhub.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import com.github.aar0u.quickhub.android.HttpRunner.isBusy
import com.github.aar0u.quickhub.android.HttpRunner.isServerRunning
import com.github.aar0u.quickhub.model.Config
import com.github.aar0u.quickhub.service.HttpService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

private val tag = MainActivity::class.simpleName
private val versionGreater29 = Build.VERSION.SDK_INT > Build.VERSION_CODES.Q
private val versionGreater22 = Build.VERSION.SDK_INT > Build.VERSION_CODES.LOLLIPOP_MR1

class MainActivity : ComponentActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var webView: WebView
    private var rendererGone = false
    private var toggleState = false
    private var pathBeforePermissionRequest: String? = null
    private var storageMessage: String? = null
    private lateinit var folderPickerLauncher: ActivityResultLauncher<Uri?>
    private lateinit var permissionSettingLauncher: ActivityResultLauncher<Intent>
    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var notificationLauncher: ActivityResultLauncher<String>

    // Enabled by the page while a D-pad has focus in the log: Back then returns to Start/Stop instead of exiting.
    private val backToControls = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            webView.evaluateJavascript("focusServerButton()", null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Log.init(this)

        super.onCreate(savedInstanceState)
        pathBeforePermissionRequest = savedInstanceState?.getString("pathBeforePermissionRequest")
        storageMessage = savedInstanceState?.getString("storageMessage")
        toggleState = storageRoot == selectedPath

        initLaunchers()
        onBackPressedDispatcher.addCallback(this, backToControls)
        initWebView()
    }

    override fun onStart() {
        super.onStart()
        if (rendererGone) initWebView()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView() {
        rendererGone = false
        webView = WebView(this)
        setContentView(webView)
        Log.setWebView(webView)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (url == "file:///android_asset/control.html") {
                    view.evaluateJavascript("onLogHistory(${JSONArray(Log.recentLines())})", null)
                    syncStorageView(view)
                    view.evaluateJavascript("onServerStateChanged($isServerRunning, $isBusy)", null)
                }
            }

            // Without this, a renderer that crashes or is killed for memory takes the app and its server down too.
            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.clearWebView(view)
                Log.e(tag, "WebView renderer gone, crashed: ${detail.didCrash()}")
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                backToControls.isEnabled = false
                rendererGone = true
                // In the background the page waits for onStart, so it does not take back memory the system just freed.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) initWebView()
                return true
            }
        }
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(Bridge(), "Android")
        webView.loadUrl("file:///android_asset/control.html")
        // Without this a D-pad remote sends keys to nothing on TV boxes.
        webView.requestFocus()
    }

    private fun initLaunchers() {
        folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) {
                val folderPath = primaryDocumentPath(
                    uri.authority,
                    try { DocumentsContract.getTreeDocumentId(uri) } catch (_: IllegalArgumentException) { null },
                    storageRoot
                )
                if (folderPath == null) {
                    val message = "Choose a folder on internal storage. The previous selection is unchanged."
                    storageMessage = message
                    Log.e(tag, message)
                } else {
                    storageMessage = null
                    Log.i(tag, "Root folder: $folderPath")
                    selectPath(folderPath)
                }
            }
            syncStorageView()
        }

        permissionSettingLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                Log.i(tag, "Activity result: $it")
                finishStoragePermissionRequest()
            }

        permissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
                Log.i(tag, "Activity result: $permissions")
                finishStoragePermissionRequest()
            }

        notificationLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                Log.i(tag, "Notification permission granted: $granted")
                requestIgnoreBatteryOptimizations()
            }
    }

    private fun checkStoragePermissions() = hasStoragePermission(this)

    // Without the notification permission the foreground service still runs, but its notification is hidden.
    private fun requestBackgroundAllowances() {
        val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestIgnoreBatteryOptimizations()
        }
    }

    // Asked once: battery optimization can still stop a foreground service on some vendors' Android builds.
    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        if (!versionGreater22) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (power.isIgnoringBatteryOptimizations(packageName) || sharedPreferences.getBoolean("batteryPromptShown", false)) return
        sharedPreferences.edit().putBoolean("batteryPromptShown", true).apply()
        // TV boxes often ship without this settings screen.
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))
            )
        } catch (_: ActivityNotFoundException) {
            Log.i(tag, "Battery optimization settings are not available on this device")
        }
    }

    private fun requestStoragePermissions() {
        if (versionGreater29) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            intent.data = Uri.parse("package:$packageName")
            permissionSettingLauncher.launch(intent)
        } else if (versionGreater22) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun updateToggleState(isChecked: Boolean) {
        storageMessage = null
        if (isChecked) selectPath(storageRoot) else setSelectedPath(sharedPreferences.getString("customPath", null))
        syncStorageView()
    }

    // Any shared path needs all-files access on Android 11+ (and legacy permissions before), not only the storage root.
    private fun selectPath(path: String) {
        if (!checkStoragePermissions()) {
            pathBeforePermissionRequest = selectedPath
            setSelectedPath(path)
            syncStorageView()
            requestStoragePermissions()
        } else {
            setSelectedPath(path)
        }
    }

    private fun finishStoragePermissionRequest() {
        if (!checkStoragePermissions()) {
            setSelectedPath(pathBeforePermissionRequest)
            storageMessage = "Storage permission was not granted. The previous selection is unchanged."
        }
        pathBeforePermissionRequest = null
        syncStorageView()
    }

    private val storageRoot: String
        get() = Environment.getExternalStorageDirectory().absolutePath

    private val selectedPath: String?
        get() = sharedPreferences.getString("path", null)

    private fun setSelectedPath(path: String?) {
        sharedPreferences.edit().apply {
            putString("path", path)
            if (path != null && path != storageRoot) putString("customPath", path)
        }.apply()
        toggleState = path == storageRoot
    }

    private fun syncStorageView(view: WebView = webView) {
        val path = selectedPath
        val displayPath = path?.let { JSONObject.quote(it) } ?: "null"
        val note = storageMessage ?: if (path != null && !checkStoragePermissions()) "Storage permission is required to share this folder." else null
        val displayNote = note?.let { JSONObject.quote(it) } ?: "null"
        view.evaluateJavascript("onStorageStateChanged($toggleState, $displayPath, $displayNote, $versionGreater29)", null)
    }

    private fun getSerConfig(): Config? {
        return serverConfig(applicationContext)
    }

    private fun callJs(script: String) {
        mainHandler.post { webView.evaluateJavascript(script, null) }
    }

    private fun handleServerButtonClick() {
        if (isBusy) return
        isBusy = true
        callJs("onServerStateChanged($isServerRunning, true)")

        if (isServerRunning) {
            Log.i(tag, "Stopping HTTP server")
            ServerService.stop(this)
        } else {
            Log.i(tag, "Starting HTTP server")
            // Checked here only to explain a refusal; the service reads the config again when it starts.
            getSerConfig()?.let {
                ServerService.start(this)
                requestBackgroundAllowances()
            } ?: run {
                Log.e(tag, if (selectedPath == null) "Choose a folder before starting" else "Storage permission is required")
                isBusy = false
                callJs("onServerStateChanged($isServerRunning, false)")
            }
        }
    }

    private val sharedPreferences by lazy {
        applicationContext.getSharedPreferences("_preferences", MODE_PRIVATE)
    }

    inner class Bridge {
        @JavascriptInterface
        fun toggleServer() = mainHandler.post { handleServerButtonClick() }

        @JavascriptInterface
        fun openFolderPicker() {
            mainHandler.post {
                if (versionGreater29) folderPickerLauncher.launch(null)
            }
        }

        @JavascriptInterface
        fun onToggleSd(checked: Boolean) = mainHandler.post { updateToggleState(checked) }

        @JavascriptInterface
        fun hasTouchScreen() = packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

        @JavascriptInterface
        fun setBackToControls(enabled: Boolean) = mainHandler.post { backToControls.isEnabled = enabled }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pathBeforePermissionRequest", pathBeforePermissionRequest)
        outState.putString("storageMessage", storageMessage)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        Log.clearWebView(webView)
        webView.destroy()
        super.onDestroy()
    }
}

internal fun createServerListener(context: Context) = object : HttpService.CallBackListener {
    override fun openLog(): InputStream = Log.file.inputStream()

    override fun onFileReceived(file: File) = installApk(context, file)
}

private fun installApk(context: Context, file: File) {
    if (file.path.endsWith(".apk")) {
        val apkUri = FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file)
        Log.i(tag, "Install APK: $file")
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            setDataAndType(apkUri, "application/vnd.android.package-archive")
        }
        context.startActivity(installIntent)
    }
}
