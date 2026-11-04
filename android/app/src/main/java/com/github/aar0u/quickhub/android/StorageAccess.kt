package com.github.aar0u.quickhub.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.github.aar0u.quickhub.model.Config

internal const val SERVER_PORT = 3006

internal fun hasStoragePermission(context: Context): Boolean = when {
    Build.VERSION.SDK_INT > Build.VERSION_CODES.Q -> Environment.isExternalStorageManager()
    Build.VERSION.SDK_INT > Build.VERSION_CODES.LOLLIPOP_MR1 ->
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    else -> true
}

// Shared by the activity and by ServerService, which restarts the server after the system kills the process.
internal fun serverConfig(context: Context): Config? {
    val path = context.getSharedPreferences("_preferences", Context.MODE_PRIVATE).getString("path", null)
    return path?.takeIf { hasStoragePermission(context) }?.let { Config(it, SERVER_PORT, overwrite = true) }
}
