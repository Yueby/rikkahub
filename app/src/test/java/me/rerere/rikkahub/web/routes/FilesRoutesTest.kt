package me.rerere.rikkahub.web.routes

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.web.dto.UploadFilesResponseDto
import me.rerere.rikkahub.web.dto.UploadedFileDto
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class FilesRoutesTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun configureSlf4jForJvmTests() {
            // Avoid slf4j-android calling unmocked android.util.Log.isLoggable during JVM unit tests.
            System.setProperty("slf4j.provider", "org.slf4j.helpers.NOP_FallbackServiceProvider")
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val client = OkHttpClient()

    private val inertHtmlBytes = "<!doctype html><p>inert fixture</p>".toByteArray()
    private val inertSvgBytes = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()
    private val minimalPngBytes = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
        0x00,
        0x00,
        0x00,
        0x0D,
        0x49,
        0x48,
        0x44,
        0x52,
    )

    private class FakeFilesRouteStore(
        private val filesDir: File,
    ) : FilesRouteStore {
        private val nextId = AtomicLong(1)
        val entitiesById = LinkedHashMap<Long, ManagedFileEntity>()
        val entitiesByPath = LinkedHashMap<String, ManagedFileEntity>()

        override suspend fun saveUpload(bytes: ByteArray, displayName: String, mimeType: String): UploadedFileDto {
            val id = nextId.getAndIncrement()
            val uploadDir = File(filesDir, "upload").apply { mkdirs() }
            val ext = displayName.substringAfterLast('.', "").ifBlank { "bin" }
            val file = File(uploadDir, "file-$id.$ext")
            file.writeBytes(bytes)
            val relativePath = "upload/${file.name}"
            val entity = ManagedFileEntity(
                id = id,
                folder = "upload",
                relativePath = relativePath,
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L,
            )
            entitiesById[id] = entity
            entitiesByPath[relativePath] = entity
            return UploadedFileDto(
                id = id,
                url = file.toURI().toString(),
                fileName = displayName,
                mime = mimeType,
                size = bytes.size.toLong(),
            )
        }

        fun seedLegacyEntity(
            relativePath: String,
            displayName: String,
            mimeType: String,
            bytes: ByteArray,
        ): ManagedFileEntity {
            val id = nextId.getAndIncrement()
            val file = File(filesDir, relativePath)
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            val entity = ManagedFileEntity(
                id = id,
                folder = "upload",
                relativePath = relativePath,
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L,
            )
            entitiesById[id] = entity
            entitiesByPath[relativePath] = entity
            return entity
        }

        override suspend fun delete(id: Long): Boolean {
            val removed = entitiesById.remove(id) ?: return false
            entitiesByPath.remove(removed.relativePath)
            File(filesDir, removed.relativePath).delete()
            return true
        }

        override suspend fun get(id: Long): ManagedFileEntity? = entitiesById[id]

        override suspend fun getByRelativePath(relativePath: String): ManagedFileEntity? =
            entitiesByPath[relativePath]

        override fun getFile(entity: ManagedFileEntity): File = File(filesDir, entity.relativePath)
    }

    private fun withServer(
        block: (baseUrl: String, store: FakeFilesRouteStore, filesDir: File) -> Unit,
    ) {
        val filesDir = tempFolder.newFolder("files")
        val store = FakeFilesRouteStore(filesDir)
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(ContentNegotiation) {
                json(JsonInstant)
            }
            routing {
                route("/api") {
                    filesRoutes(store = store, filesDir = filesDir)
                }
            }
        }
        server.start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            block("http://127.0.0.1:$port", store, filesDir)
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `upload sanitizes executable document MIME types and serves them as sandboxed attachments`() {
        withServer { baseUrl, store, _ ->
            val htmlUpload = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    name = "file",
                    filename = "probe.html",
                    body = inertHtmlBytes.toRequestBody("text/html; charset=utf-8".toMediaType()),
                )
                .build()

            val uploadResponse = client.newCall(
                Request.Builder()
                    .url("$baseUrl/api/files/upload")
                    .post(htmlUpload)
                    .build()
            ).execute()
            assertEquals(201, uploadResponse.code)
            val uploaded = JsonInstant.decodeFromString<UploadFilesResponseDto>(uploadResponse.body.string())
            val uploadedFile = uploaded.files.single()
            assertEquals("application/octet-stream", uploadedFile.mime)
            assertEquals("application/octet-stream", store.entitiesById[uploadedFile.id]?.mimeType)

            val byIdResponse = client.newCall(
                Request.Builder()
                    .url("$baseUrl/api/files/id/${uploadedFile.id}")
                    .get()
                    .build()
            ).execute()
            assertEquals(200, byIdResponse.code)
            assertEquals("application/octet-stream", byIdResponse.header("Content-Type"))
            assertEquals("nosniff", byIdResponse.header("X-Content-Type-Options"))
            assertEquals(FILE_SECURITY_CSP, byIdResponse.header("Content-Security-Policy"))
            assertEquals("attachment; filename=\"probe.html\"", byIdResponse.header("Content-Disposition"))
            assertTrue(inertHtmlBytes.contentEquals(byIdResponse.body.bytes()))
        }
    }

    @Test
    fun `legacy stored HTML and SVG records are still downgraded on download`() {
        withServer { baseUrl, store, _ ->
            val legacyHtml = store.seedLegacyEntity(
                relativePath = "upload/legacy-probe.html",
                displayName = "legacy-probe.html",
                mimeType = "TEXT/HTML; charset=UTF-8",
                bytes = inertHtmlBytes,
            )
            val legacySvg = store.seedLegacyEntity(
                relativePath = "upload/legacy-probe.svg",
                displayName = "legacy-probe.svg",
                mimeType = "image/svg+xml",
                bytes = inertSvgBytes,
            )

            listOf(
                legacyHtml to "legacy-probe.html",
                legacySvg to "legacy-probe.svg"
            ).forEach { (entity, expectedName) ->
                val response = client.newCall(
                    Request.Builder()
                        .url("$baseUrl/api/files/id/${entity.id}")
                        .get()
                        .build()
                ).execute()
                assertEquals(200, response.code)
                assertEquals("application/octet-stream", response.header("Content-Type"))
                assertEquals("nosniff", response.header("X-Content-Type-Options"))
                assertEquals(FILE_SECURITY_CSP, response.header("Content-Security-Policy"))
                assertEquals("attachment; filename=\"$expectedName\"", response.header("Content-Disposition"))
                response.close()
            }
        }
    }

    @Test
    fun `path route forces attachment for html and svg while allowing inline png with nosniff and csp`() {
        withServer { baseUrl, _, filesDir ->
            val uploadDir = File(filesDir, "upload").apply { mkdirs() }
            File(uploadDir, "local-probe.html").writeBytes(inertHtmlBytes)
            File(uploadDir, "local-probe.svg").writeBytes(inertSvgBytes)
            File(uploadDir, "local-probe.png").writeBytes(minimalPngBytes)

            val htmlResponse = client.newCall(
                Request.Builder().url("$baseUrl/api/files/path/upload/local-probe.html").get().build()
            ).execute()
            assertEquals(200, htmlResponse.code)
            assertEquals("application/octet-stream", htmlResponse.header("Content-Type"))
            assertEquals("nosniff", htmlResponse.header("X-Content-Type-Options"))
            assertEquals(FILE_SECURITY_CSP, htmlResponse.header("Content-Security-Policy"))
            assertEquals("attachment; filename=\"local-probe.html\"", htmlResponse.header("Content-Disposition"))
            htmlResponse.close()

            val svgResponse = client.newCall(
                Request.Builder().url("$baseUrl/api/files/path/upload/local-probe.svg").get().build()
            ).execute()
            assertEquals(200, svgResponse.code)
            assertEquals("application/octet-stream", svgResponse.header("Content-Type"))
            assertEquals("nosniff", svgResponse.header("X-Content-Type-Options"))
            assertEquals(FILE_SECURITY_CSP, svgResponse.header("Content-Security-Policy"))
            assertEquals("attachment; filename=\"local-probe.svg\"", svgResponse.header("Content-Disposition"))
            svgResponse.close()

            val pngResponse = client.newCall(
                Request.Builder().url("$baseUrl/api/files/path/upload/local-probe.png").get().build()
            ).execute()
            assertEquals(200, pngResponse.code)
            assertEquals("image/png", pngResponse.header("Content-Type"))
            assertEquals("nosniff", pngResponse.header("X-Content-Type-Options"))
            assertEquals(FILE_SECURITY_CSP, pngResponse.header("Content-Security-Policy"))
            assertNull(pngResponse.header("Content-Disposition"))
            assertTrue(minimalPngBytes.contentEquals(pngResponse.body.bytes()))
        }
    }

    @Test
    fun `upload preserves safe inline png and renders inline via id route`() {
        withServer { baseUrl, _, _ ->
            val pngUpload = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    name = "file",
                    filename = "sample.png",
                    body = minimalPngBytes.toRequestBody("IMAGE/PNG".toMediaType()),
                )
                .build()

            val uploadResponse = client.newCall(
                Request.Builder().url("$baseUrl/api/files/upload").post(pngUpload).build()
            ).execute()
            assertEquals(201, uploadResponse.code)
            val uploaded = JsonInstant.decodeFromString<UploadFilesResponseDto>(uploadResponse.body.string())
            val uploadedFile = uploaded.files.single()
            assertEquals("image/png", uploadedFile.mime)

            val byIdResponse = client.newCall(
                Request.Builder().url("$baseUrl/api/files/id/${uploadedFile.id}").get().build()
            ).execute()
            assertEquals(200, byIdResponse.code)
            assertEquals("image/png", byIdResponse.header("Content-Type"))
            assertEquals("nosniff", byIdResponse.header("X-Content-Type-Options"))
            assertEquals(FILE_SECURITY_CSP, byIdResponse.header("Content-Security-Policy"))
            assertNull(byIdResponse.header("Content-Disposition"))
            byIdResponse.close()
        }
    }

    @Test
    fun `mime normalization and filename sanitization handle edge cases`() {
        assertEquals("text/html", normalizeMimeType("TEXT/HTML; charset=utf-8"))
        assertEquals("image/png", normalizeMimeType("  Image/PNG ; name=a.png "))
        assertEquals("application/octet-stream", normalizeMimeType(null))
        assertEquals("application/octet-stream", normalizeMimeType("   "))
        assertEquals("application/octet-stream", normalizeMimeType("text/html\r\nX-Injected: 1"))

        assertEquals("application/octet-stream", sanitizeUploadedMimeType("text/html; charset=utf-8"))
        assertEquals("application/octet-stream", sanitizeUploadedMimeType("image/svg+xml"))
        assertEquals("application/octet-stream", sanitizeUploadedMimeType("application/xhtml+xml"))
        assertEquals("application/octet-stream", sanitizeUploadedMimeType("text/xml"))
        assertEquals("application/octet-stream", sanitizeUploadedMimeType("application/xml"))
        assertEquals("image/png", sanitizeUploadedMimeType("IMAGE/PNG; charset=binary"))
        assertEquals("application/pdf", sanitizeUploadedMimeType("application/pdf"))

        assertEquals("probe.html", sanitizeContentDispositionFilename("probe.html"))
        assertEquals("probe.html", sanitizeContentDispositionFilename("../../dir/probe.html"))
        assertEquals("probe.html", sanitizeContentDispositionFilename("C:\\temp\\probe.html"))
        assertEquals("evilX-Test: 1.html", sanitizeContentDispositionFilename("evil\r\nX-Test: 1.html"))
        assertEquals("quoted.html", sanitizeContentDispositionFilename("\"quoted\".html"))
        assertEquals("file", sanitizeContentDispositionFilename("\r\n\"/\\"))
    }
}
