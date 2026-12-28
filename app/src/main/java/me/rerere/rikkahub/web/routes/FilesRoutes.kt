package me.rerere.rikkahub.web.routes

import android.content.Context
import androidx.core.net.toUri
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.request.path
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readAvailable
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromBytes
import me.rerere.rikkahub.web.BadRequestException
import me.rerere.rikkahub.web.NotFoundException
import me.rerere.rikkahub.web.dto.UploadFilesResponseDto
import me.rerere.rikkahub.web.dto.UploadedFileDto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

private const val MAX_UPLOAD_FILE_SIZE_BYTES = 20 * 1024 * 1024 // 20 MB
private const val DEFAULT_MIME_TYPE = "application/octet-stream"
internal const val FILE_SECURITY_CSP = "default-src 'none'; sandbox"

private val MIME_TYPE_REGEX = Regex("^[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+$")

private val SAFE_INLINE_MIME_TYPES = setOf(
    // Bitmap images
    "image/png",
    "image/jpeg",
    "image/gif",
    "image/webp",
    "image/avif",
    // Audio
    "audio/mpeg",
    "audio/wav",
    "audio/ogg",
    // Video
    "video/mp4",
    "video/webm",
)

private val EXECUTABLE_DOCUMENT_MIME_TYPES = setOf(
    "text/html",
    "image/svg+xml",
    "application/xhtml+xml",
    "text/xml",
    "application/xml",
)

internal interface FilesRouteStore {
    suspend fun saveUpload(bytes: ByteArray, displayName: String, mimeType: String): UploadedFileDto
    suspend fun delete(id: Long): Boolean
    suspend fun get(id: Long): ManagedFileEntity?
    suspend fun getByRelativePath(relativePath: String): ManagedFileEntity?
    fun getFile(entity: ManagedFileEntity): File
}

private class FilesManagerRouteStore(
    private val filesManager: FilesManager,
) : FilesRouteStore {
    override suspend fun saveUpload(bytes: ByteArray, displayName: String, mimeType: String): UploadedFileDto {
        val entity = filesManager.saveUploadFromBytes(
            bytes = bytes,
            displayName = displayName,
            mimeType = mimeType,
        )
        return entity.toUploadedFileDto(filesManager)
    }

    override suspend fun delete(id: Long): Boolean = filesManager.delete(id, deleteFromDisk = true)

    override suspend fun get(id: Long): ManagedFileEntity? = filesManager.get(id)

    override suspend fun getByRelativePath(relativePath: String): ManagedFileEntity? =
        filesManager.getByRelativePath(relativePath)

    override fun getFile(entity: ManagedFileEntity): File = filesManager.getFile(entity)
}

private val ALLOWED_WEB_FILE_FOLDERS = setOf(
    FileFolders.UPLOAD,
    "images",
    FileFolders.MEDIA_CREATION,
)

fun Route.filesRoutes(
    filesManager: FilesManager,
    context: Context
) {
    filesRoutes(
        store = FilesManagerRouteStore(filesManager),
        filesDir = context.filesDir,
    )
}

internal fun Route.filesRoutes(
    store: FilesRouteStore,
    filesDir: File,
) {
    route("/files") {
        // POST /api/files/upload - Upload files
        post("/upload") {
            val multipart = call.receiveMultipart()
            val uploadedFiles = mutableListOf<UploadedFileDto>()

            while (true) {
                val part = multipart.readPart() ?: break
                try {
                    when (part) {
                        is PartData.FileItem -> {
                            val originalFileName = part.originalFileName
                                ?.takeIf { it.isNotBlank() }
                                ?: "file"
                            val displayName = sanitizeDisplayName(originalFileName)
                            val mimeType = sanitizeUploadedMimeType(part.contentType?.toString())
                            val bytes = readPartBytes(part, MAX_UPLOAD_FILE_SIZE_BYTES)
                            if (bytes.isEmpty()) {
                                throw BadRequestException("Uploaded file is empty")
                            }

                            val uploaded = store.saveUpload(
                                bytes = bytes,
                                displayName = displayName,
                                mimeType = mimeType,
                            )
                            uploadedFiles.add(uploaded)
                        }

                        else -> {
                            // Ignore non-file fields.
                        }
                    }
                } finally {
                    part.dispose()
                }
            }

            if (uploadedFiles.isEmpty()) {
                throw BadRequestException("No files uploaded")
            }

            call.respond(
                status = HttpStatusCode.Created,
                message = UploadFilesResponseDto(files = uploadedFiles)
            )
        }

        // DELETE /api/files/{id} - Delete uploaded file
        delete("/{id}") {
            val idParam = call.pathParameters["id"]
                ?: throw BadRequestException("Missing file id")
            val id = idParam.toLongOrNull()
                ?: throw BadRequestException("Invalid file id")

            val deleted = store.delete(id)
            if (!deleted) {
                throw NotFoundException("File not found")
            }

            call.respond(HttpStatusCode.OK, mapOf("status" to "deleted"))
        }

        // GET /api/files/id/{id} - Get file by ID
        get("/id/{id}") {
            val idParam = call.pathParameters["id"]
                ?: throw BadRequestException("Missing file id")
            val id = idParam.toLongOrNull()
                ?: throw BadRequestException("Invalid file id")

            val entity = store.get(id)
                ?: throw NotFoundException("File not found")

            val file = store.getFile(entity)
            if (!file.exists()) {
                throw NotFoundException("File not found on disk")
            }

            call.respondSafeFile(
                file = file,
                rawMimeType = entity.mimeType,
                downloadFileName = entity.displayName.ifBlank { file.name },
            )
        }

        // GET /api/files/path/{...} - Get file by relative path
        filePathRoute(
            filesDirProvider = { filesDir },
            resolveManagedFile = { relativePath -> store.getByRelativePath(relativePath) },
        )
    }
}

internal fun Route.filePathRoute(
    filesDirProvider: () -> File,
    resolveManagedFile: suspend (String) -> ManagedFileEntity?,
) {
    get("/path/{path...}") {
        val rawRelativePath = call.request.path().substringAfter("/path/", missingDelimiterValue = "")
        if (rawRelativePath.isEmpty() ||
            rawRelativePath.startsWith("/") ||
            rawRelativePath.endsWith("/") ||
            rawRelativePath.contains("//")
        ) {
            throw BadRequestException("Invalid file path")
        }

        val (relativePath, canonicalFile) = resolveAllowedWebFile(
            filesDir = filesDirProvider(),
            pathSegments = call.pathParameters.getAll("path"),
        )

        // Use managed file MIME type first because on-disk file names are UUID-only.
        val managedFile = resolveManagedFile(relativePath)
        val managedFileMime = managedFile?.mimeType
        val contentType = if (!managedFileMime.isNullOrBlank()) {
            managedFileMime
        } else {
            when (canonicalFile.extension.lowercase()) {
                "jpg", "jpeg" -> ContentType.Image.JPEG.toString()
                "png" -> ContentType.Image.PNG.toString()
                "gif" -> ContentType.Image.GIF.toString()
                "webp" -> ContentType("image", "webp").toString()
                "avif" -> ContentType("image", "avif").toString()
                "svg" -> ContentType.Image.SVG.toString()
                "pdf" -> ContentType.Application.Pdf.toString()
                "json" -> ContentType.Application.Json.toString()
                "txt", "log", "conf", "config", "diff", "patch" -> ContentType.Text.Plain.toString()
                "md" -> ContentType("text", "markdown").toString()
                "html", "htm" -> ContentType.Text.Html.toString()
                "css" -> ContentType.Text.CSS.toString()
                "xml" -> ContentType.Text.Xml.toString()
                "csv" -> ContentType.Text.CSV.toString()
                "yml", "yaml" -> ContentType("text", "yaml").toString()
                "ini", "toml", "env" -> ContentType.Text.Plain.toString()
                "go", "py", "rs", "java", "kt", "c", "cpp", "h", "cs", "rb", "php",
                "swift", "dart", "scala", "sh", "bash", "zsh", "js", "ts", "tsx",
                "jsx", "vue", "scss", "less", "sql", "graphql", "proto" -> ContentType.Text.Plain.toString()
                "mp4" -> ContentType("video", "mp4").toString()
                "webm" -> ContentType("video", "webm").toString()
                "mp3" -> ContentType.Audio.MPEG.toString()
                "wav" -> ContentType("audio", "wav").toString()
                "ogg" -> ContentType("audio", "ogg").toString()
                else -> ContentType.Application.OctetStream.toString()
            }
        }

        call.respondSafeFile(
            file = canonicalFile,
            rawMimeType = contentType,
            downloadFileName = managedFile?.displayName?.ifBlank { canonicalFile.name } ?: canonicalFile.name,
        )
    }
}

internal fun resolveAllowedWebFile(
    filesDir: File,
    pathSegments: List<String>?,
): Pair<String, File> {
    if (pathSegments.isNullOrEmpty()) {
        throw BadRequestException("Missing file path")
    }

    if (pathSegments.any { segment ->
            segment.isEmpty() ||
                segment == "." ||
                segment == ".." ||
                segment.contains('/') ||
                segment.contains('\\') ||
                segment.contains('\u0000')
        }
    ) {
        throw BadRequestException("Invalid file path")
    }

    val relativePath = pathSegments.joinToString("/")
    if (relativePath.startsWith("/") ||
        relativePath.contains("..") ||
        relativePath.contains('\\') ||
        relativePath.contains('\u0000')
    ) {
        throw BadRequestException("Invalid file path")
    }

    val allowedFolder = pathSegments.first()
    if (allowedFolder !in ALLOWED_WEB_FILE_FOLDERS || pathSegments.size < 2) {
        throw BadRequestException("Invalid file path")
    }

    val allowedRoot = try {
        File(filesDir, allowedFolder).canonicalFile
    } catch (_: IOException) {
        throw BadRequestException("Invalid file path")
    }
    val canonicalFile = try {
        File(filesDir, relativePath).canonicalFile
    } catch (_: IOException) {
        throw BadRequestException("Invalid file path")
    }

    val allowedRootPath = allowedRoot.toPath()
    val canonicalPath = canonicalFile.toPath()
    if (!canonicalPath.startsWith(allowedRootPath) || canonicalPath == allowedRootPath) {
        throw BadRequestException("Invalid file path")
    }

    if (!canonicalFile.exists() || !canonicalFile.isFile) {
        throw NotFoundException("File not found")
    }

    return relativePath to canonicalFile
}

internal fun normalizeMimeType(rawMimeType: String?): String {
    val candidate = rawMimeType
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase()
        .orEmpty()
    return if (candidate.isNotEmpty() && MIME_TYPE_REGEX.matches(candidate)) {
        candidate
    } else {
        DEFAULT_MIME_TYPE
    }
}

internal fun sanitizeUploadedMimeType(rawMimeType: String?): String {
    val normalized = normalizeMimeType(rawMimeType)
    return if (normalized in EXECUTABLE_DOCUMENT_MIME_TYPES) {
        DEFAULT_MIME_TYPE
    } else {
        normalized
    }
}

internal fun sanitizeContentDispositionFilename(fileName: String): String {
    val baseName = fileName
        .substringAfterLast('/')
        .substringAfterLast('\\')
    val cleaned = buildString(baseName.length) {
        for (ch in baseName) {
            if (ch in '\u0020'..'\u007E' && ch != '"' && ch != '\\' && ch != '/') {
                append(ch)
            }
        }
    }.trim()
    return cleaned.ifBlank { "file" }
}

private suspend fun ApplicationCall.respondSafeFile(
    file: File,
    rawMimeType: String?,
    downloadFileName: String,
) {
    val normalizedMime = normalizeMimeType(rawMimeType)
    val isSafeInline = normalizedMime in SAFE_INLINE_MIME_TYPES
    val responseContentType = if (isSafeInline) {
        ContentType.parse(normalizedMime)
    } else {
        ContentType.Application.OctetStream
    }

    response.header("X-Content-Type-Options", "nosniff")
    response.header("Content-Security-Policy", FILE_SECURITY_CSP)
    if (!isSafeInline) {
        val safeFileName = sanitizeContentDispositionFilename(downloadFileName)
        response.header(
            HttpHeaders.ContentDisposition,
            "attachment; filename=\"$safeFileName\"",
        )
    }

    respond(LocalFileContent(file, responseContentType))
}

// GET /api/assets/{...} - Get file from app assets
fun Route.assetsRoutes(context: Context) {
    route("/assets") {
        get("/{path...}") {
            val relativePath = call.pathParameters.getAll("path")?.joinToString("/")
                ?: throw BadRequestException("Missing asset path")

            if (relativePath.contains("..") || relativePath.startsWith("/")) {
                throw BadRequestException("Invalid asset path")
            }

            val contentType = when (relativePath.substringAfterLast('.').lowercase()) {
                "jpg", "jpeg" -> ContentType.Image.JPEG
                "png" -> ContentType.Image.PNG
                "gif" -> ContentType.Image.GIF
                "webp" -> ContentType("image", "webp")
                "svg" -> ContentType.Image.SVG
                "json" -> ContentType.Application.Json
                "html" -> ContentType.Text.Html
                "txt" -> ContentType.Text.Plain
                else -> ContentType.Application.OctetStream
            }

            try {
                val inputStream = context.assets.open(relativePath)
                call.response.header("Content-Type", contentType.toString())
                call.respondOutputStream {
                    inputStream.use { it.copyTo(this) }
                }
            } catch (_: Exception) {
                throw NotFoundException("Asset not found: $relativePath")
            }
        }
    }
}

private suspend fun readPartBytes(part: PartData.FileItem, maxBytes: Int): ByteArray {
    val input = part.provider()
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var totalBytes = 0

    while (true) {
        val read = input.readAvailable(buffer, 0, buffer.size)
        if (read <= 0) break

        totalBytes += read
        if (totalBytes > maxBytes) {
            throw BadRequestException("File too large: max ${maxBytes / (1024 * 1024)} MB")
        }

        output.write(buffer, 0, read)
    }

    return output.toByteArray()
}

private fun sanitizeDisplayName(fileName: String): String {
    val normalized = fileName.substringAfterLast('/').substringAfterLast('\\')
    return normalized
        .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
        .ifBlank { "file" }
}

private fun ManagedFileEntity.toUploadedFileDto(filesManager: FilesManager) = UploadedFileDto(
    id = id,
    url = filesManager.getFile(this).toUri().toString(),
    fileName = displayName,
    mime = mimeType,
    size = sizeBytes,
)
