package com.github.aar0u.quickhub.android

import java.io.File
import java.io.IOException

internal fun primaryDocumentPath(authority: String?, treeId: String?, storageRoot: String): String? {
    if (authority != "com.android.externalstorage.documents" || treeId == null) return null
    val parts = treeId.split(':', limit = 2)
    if (parts.size != 2 || parts[0] != "primary") return null
    return try {
        val root = File(storageRoot).canonicalFile
        val selected = File(root, parts[1]).canonicalFile
        selected.path.takeIf { selected == root || selected.path.startsWith(root.path + File.separator) }
    } catch (_: IOException) {
        null
    }
}
