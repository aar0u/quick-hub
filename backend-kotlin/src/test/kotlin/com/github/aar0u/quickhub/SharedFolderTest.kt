package com.github.aar0u.quickhub

import com.github.aar0u.quickhub.model.Config
import com.github.aar0u.quickhub.service.HttpService
import com.google.gson.Gson
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Requests must not read or write outside the shared folder. backend-node/test/sharedFolder.test.js has the same cases.
class SharedFolderTest {
    private val temp = Files.createTempDirectory("quick-hub").toFile()
    private val share = File(temp, "share")
    private val outsideDirs = listOf("..", "../", "sub/../..", "../share-other", "../new", "a\u0000")
    private lateinit var server: HttpService

    @BeforeTest
    fun setUp() {
        File(share, "sub").mkdirs()
        File(share, "sub/inside.txt").writeText("inside")
        File(temp, "secret.txt").writeText("SECRET")
        // Shares the prefix of the shared folder's name.
        File(temp, "share-other").mkdirs()
        File(temp, "share-other/secret.txt").writeText("SECRET")
        server = HttpService(Config(workingDir = share.path, host = "127.0.0.1", port = 0))
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop()
        temp.deleteRecursively()
    }

    @Test
    fun `list and check reject folders outside`() {
        for (dirname in outsideDirs) {
            assertEquals(400, post("/file/list", mapOf("dirname" to dirname)).first, "list $dirname")
            val check = post("/file/check", mapOf("dirname" to dirname, "filename" to "secret.txt"))
            assertEquals(400, check.first, "check $dirname")
            assertFalse("already exists" in check.second, "check $dirname")
        }
        assertFalse("already exists" in post("/file/check", mapOf("filename" to "../secret.txt")).second)
        // An absolute path stays below the shared folder instead of replacing it.
        assertFalse("secret" in post("/file/list", mapOf("dirname" to temp.path)).second)
    }

    @Test
    fun `upload writes nothing outside`() {
        val before = outsideFiles()
        for (dirname in outsideDirs) {
            assertEquals(400, upload(dirname, "secret.txt"), "upload $dirname")
        }
        assertEquals(400, upload("", ".."))
        assertEquals(200, upload("", "../base-name.txt"))
        assertTrue(File(share, "base-name.txt").isFile)
        assertEquals(before, outsideFiles())
    }

    @Test
    fun `get serves nothing outside`() {
        val paths = listOf("../secret.txt", "%2e%2e/secret.txt", "..%2fsecret.txt", "sub/../../secret.txt", "..%5csecret.txt")
        for (path in paths.flatMap { listOf("/file/$it", "/$it", "/js/../$it") } + "/file/${temp.path}/secret.txt") {
            val (status, body) = request(path)
            assertEquals(404, status, path)
            assertFalse("SECRET" in body, path)
        }
        // Static files are looked up from the working directory, which is this project during tests.
        assertTrue(File("../static/../backend-kotlin/build.gradle.kts").isFile)
        assertEquals(404, request("/../backend-kotlin/build.gradle.kts").first)
    }

    @Test
    fun `overwriting keeps permissions and symlinks`() {
        if (File.separatorChar == '\\') return
        val real = File(share, "sub/private.txt").apply { writeText("old") }.toPath()
        val link = File(share, "link.txt").toPath()
        val ownerOnly = PosixFilePermissions.fromString("rw-------")
        Files.setPosixFilePermissions(real, ownerOnly)
        Files.createSymbolicLink(link, File("sub/private.txt").toPath())

        assertEquals(200, upload("", "link.txt"))
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("uploaded", real.toFile().readText())
        assertEquals(ownerOnly, Files.getPosixFilePermissions(real))
    }

    @Test
    fun `paths inside still work`() {
        assertTrue("inside.txt" in post("/file/list", mapOf("dirname" to "sub")).second)
        assertEquals(200 to "inside", request("/file/sub/inside.txt"))
        assertEquals(200, upload("sub/new", "..dots.txt"))
        assertTrue(File(share, "sub/new/..dots.txt").isFile)
    }

    private fun outsideFiles(): Map<String, String> = temp.walk()
        .filter { it.isFile && !it.startsWith(share) }
        .associate { it.path to it.readText() }

    private fun post(path: String, fields: Map<String, String>) = request(path) {
        setRequestProperty("Content-Type", "application/json")
        send(Gson().toJson(fields))
    }

    private fun upload(dirname: String, filename: String): Int = request("/file/add") {
        val metadata = Gson().toJson(mapOf("dirname" to dirname, "filename" to filename, "overwrite" to "true"))
        setRequestProperty("X-File-Metadata", URLEncoder.encode(metadata, "UTF-8"))
        setRequestProperty("Content-Type", "multipart/form-data; boundary=BB")
        send("--BB\r\nContent-Disposition: form-data; name=\"files\"; filename=\"x\"\r\n\r\nuploaded\r\n--BB--\r\n")
    }.first

    private fun HttpURLConnection.send(body: String) {
        doOutput = true
        outputStream.use { it.write(body.toByteArray()) }
    }

    private fun request(path: String, prepare: HttpURLConnection.() -> Unit = {}): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        connection.readTimeout = 5000
        connection.prepare()
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        return status to stream?.use { it.reader().readText() }.orEmpty()
    }
}
