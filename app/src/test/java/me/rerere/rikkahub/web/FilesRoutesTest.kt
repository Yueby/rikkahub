package me.rerere.rikkahub.web

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.web.routes.filePathRoute
import me.rerere.rikkahub.web.routes.resolveAllowedWebFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.slf4j.helpers.NOP_FallbackServiceProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files

class FilesRoutesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var siblingDir: File
    private var server: EmbeddedServer<*, *>? = null
    private var port: Int = 0
    private val managedMimeTypes = mutableMapOf<String, String>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun configureSlf4jForJvmTests() {
            System.setProperty("slf4j.provider", NOP_FallbackServiceProvider::class.java.name)
        }
    }

    @Before
    fun setUp() {
        val sandboxRoot = tempFolder.newFolder("sandbox")
        filesDir = File(sandboxRoot, "files").apply { mkdirs() }
        siblingDir = File(sandboxRoot, "files_sibling").apply { mkdirs() }

        port = ServerSocket(0).use { it.localPort }
        server = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            install(StatusPages) {
                exception<ApiException> { call, cause ->
                    call.respondText(
                        text = cause.message,
                        status = cause.status,
                    )
                }
                exception<Throwable> { call, cause ->
                    call.respondText(
                        text = cause.message ?: "Internal server error",
                        status = HttpStatusCode.InternalServerError,
                    )
                }
            }
            routing {
                route("/api/files") {
                    filePathRoute(
                        filesDirProvider = { filesDir },
                        resolveManagedFile = { relativePath ->
                            managedMimeTypes[relativePath]?.let { mimeType ->
                                ManagedFileEntity(
                                    id = 1L,
                                    folder = relativePath.substringBefore('/'),
                                    relativePath = relativePath,
                                    displayName = relativePath.substringAfterLast('/'),
                                    mimeType = mimeType,
                                    sizeBytes = 0L,
                                    createdAt = 0L,
                                    updatedAt = 0L,
                                )
                            }
                        },
                    )
                }
            }
        }.start(wait = false)
    }

    @After
    fun tearDown() {
        server?.stop(100, 500)
        server = null
    }

    private data class HttpResponse(
        val statusCode: Int,
        val body: String,
        val contentType: String?,
    )

    private fun get(path: String): HttpResponse {
        val url = URI("http://127.0.0.1:$port$path").toURL()
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 5_000
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpResponse(
                statusCode = code,
                body = body,
                contentType = connection.getHeaderField("Content-Type"),
            )
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `serves legitimate files in upload, images, and media_creation`() {
        val uploadFile = File(filesDir, "upload/legit.txt").apply {
            parentFile?.mkdirs()
            writeText("upload-ok")
        }
        File(filesDir, "images/avatar.png").apply {
            parentFile?.mkdirs()
            writeText("png-bytes")
        }
        File(filesDir, "media_creation/nested/output.webp").apply {
            parentFile?.mkdirs()
            writeText("webp-bytes")
        }
        File(filesDir, "upload/uuid-no-ext").apply {
            writeText("custom-mime-body")
        }
        managedMimeTypes["upload/uuid-no-ext"] = "image/jpeg"

        val uploadRes = get("/api/files/path/upload/${uploadFile.name}?token=test-auth")
        assertEquals(200, uploadRes.statusCode)
        assertEquals("upload-ok", uploadRes.body)
        assertEquals("application/octet-stream", uploadRes.contentType)

        val imageRes = get("/api/files/path/images/avatar.png")
        assertEquals(200, imageRes.statusCode)
        assertEquals("png-bytes", imageRes.body)
        assertTrue(imageRes.contentType.orEmpty().startsWith("image/png"))

        val mediaRes = get("/api/files/path/media_creation/nested/output.webp")
        assertEquals(200, mediaRes.statusCode)
        assertEquals("webp-bytes", mediaRes.body)
        assertTrue(mediaRes.contentType.orEmpty().startsWith("image/webp"))

        val managedRes = get("/api/files/path/upload/uuid-no-ext")
        assertEquals(200, managedRes.statusCode)
        assertEquals("custom-mime-body", managedRes.body)
        assertEquals("image/jpeg", managedRes.contentType)
    }

    @Test
    fun `rejects internal storage directories outside whitelist`() {
        File(filesDir, "datastore/settings.preferences_pb").apply {
            parentFile?.mkdirs()
            writeText("secret-prefs")
        }
        File(filesDir, "extensions_kv/store.json").apply {
            parentFile?.mkdirs()
            writeText("secret-kv")
        }
        File(filesDir, "workspaces/default/secret.txt").apply {
            parentFile?.mkdirs()
            writeText("secret-workspace")
        }
        File(filesDir, "extensions/plugin/index.js").apply {
            parentFile?.mkdirs()
            writeText("secret-extension")
        }

        assertEquals(400, get("/api/files/path/datastore/settings.preferences_pb").statusCode)
        assertEquals(400, get("/api/files/path/extensions_kv/store.json").statusCode)
        assertEquals(400, get("/api/files/path/workspaces/default/secret.txt").statusCode)
        assertEquals(400, get("/api/files/path/extensions/plugin/index.js").statusCode)
    }

    @Test
    fun `rejects traversal segments, backslashes, nul bytes, empty segments, and directory paths`() {
        File(filesDir, "upload/legit.txt").apply {
            parentFile?.mkdirs()
            writeText("upload-ok")
        }
        File(filesDir, "datastore/canary.txt").apply {
            parentFile?.mkdirs()
            writeText("canary")
        }

        assertEquals(400, get("/api/files/path/upload/%2e%2e/datastore/canary.txt").statusCode)
        assertEquals(400, get("/api/files/path/upload/..%5Cdatastore%5Ccanary.txt").statusCode)
        assertEquals(400, get("/api/files/path/upload/legit.txt%00.png").statusCode)
        assertEquals(400, get("/api/files/path/upload//legit.txt").statusCode)
        assertEquals(400, get("/api/files/path//upload/legit.txt").statusCode)
        assertEquals(400, get("/api/files/path/upload/legit.txt/").statusCode)
        assertEquals(400, get("/api/files/path/upload").statusCode)

        val invalidSegmentInputs = listOf(
            listOf("upload", "..", "datastore", "canary.txt"),
            listOf("upload", "sub\\file.txt"),
            listOf("upload", "bad\u0000name.txt"),
            listOf("upload", "", "legit.txt"),
            listOf("/upload", "legit.txt"),
            listOf("upload", "."),
            listOf("upload"),
        )
        for (segments in invalidSegmentInputs) {
            val thrown = runCatching { resolveAllowedWebFile(filesDir, segments) }.exceptionOrNull()
            assertTrue(
                "Expected BadRequestException for segments=$segments, got $thrown",
                thrown is BadRequestException,
            )
        }
    }

    @Test
    fun `rejects symlinks escaping to sibling files directory or non-whitelisted directories`() {
        val uploadDir = File(filesDir, "upload").apply { mkdirs() }
        val siblingCanary = File(siblingDir, "sibling_canary.txt").apply {
            writeText("sibling-secret")
        }
        val datastoreCanary = File(filesDir, "datastore/canary.txt").apply {
            parentFile?.mkdirs()
            writeText("datastore-secret")
        }
        val uploadSiblingDir = File(filesDir, "upload_sibling").apply { mkdirs() }
        val uploadSiblingFile = File(uploadSiblingDir, "secret.txt").apply {
            writeText("upload-sibling-secret")
        }

        Files.createSymbolicLink(
            File(uploadDir, "link_sibling.txt").toPath(),
            siblingCanary.toPath(),
        )
        Files.createSymbolicLink(
            File(uploadDir, "link_datastore.txt").toPath(),
            datastoreCanary.toPath(),
        )
        Files.createSymbolicLink(
            File(uploadDir, "link_upload_sibling.txt").toPath(),
            uploadSiblingFile.toPath(),
        )
        Files.createSymbolicLink(
            File(uploadDir, "link_sibling_dir").toPath(),
            siblingDir.toPath(),
        )

        assertEquals(400, get("/api/files/path/upload/link_sibling.txt").statusCode)
        assertEquals(400, get("/api/files/path/upload/link_datastore.txt").statusCode)
        assertEquals(400, get("/api/files/path/upload/link_upload_sibling.txt").statusCode)
        assertEquals(400, get("/api/files/path/upload/link_sibling_dir/sibling_canary.txt").statusCode)
    }

    @Test
    fun `returns 404 when whitelisted folder does not exist yet or file is missing`() {
        // Neither upload/ nor images/ has been created on disk yet.
        assertEquals(404, get("/api/files/path/upload/missing.txt").statusCode)
        assertEquals(404, get("/api/files/path/images/missing.png").statusCode)
        assertEquals(404, get("/api/files/path/media_creation/missing.webp").statusCode)
    }
}
