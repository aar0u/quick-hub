package com.github.aar0u.quickhub.android

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class StoragePathTest {
    private val authority = "com.android.externalstorage.documents"
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun resolvesPrimaryPathsAndRejectsOtherProvidersAndTraversal() {
        val root = temp.root.canonicalPath
        assertEquals(root, primaryDocumentPath(authority, "primary:", root))
        assertEquals("$root/Download/folder:name", primaryDocumentPath(authority, "primary:Download/folder:name", root))
        assertNull(primaryDocumentPath(authority, "ABCD-1234:Download", root))
        assertNull(primaryDocumentPath("other.provider", "primary:Download", root))
        assertNull(primaryDocumentPath(authority, "primary", root))
        assertNull(primaryDocumentPath(authority, null, root))
        assertNull(primaryDocumentPath(authority, "primary:../outside", root))
        assertNull(primaryDocumentPath(authority, "primary:../${root.substringAfterLast('/')}-other", root))
    }

    @Test
    fun keepsStorageRootSpellingWhenRootIsASymlink() {
        val real = temp.newFolder("real")
        val link = File(temp.root, "link").also { Files.createSymbolicLink(it.toPath(), real.toPath()) }.path
        assertEquals(link, primaryDocumentPath(authority, "primary:", link))
        assertEquals("$link/Download", primaryDocumentPath(authority, "primary:Download", link))
    }
}
