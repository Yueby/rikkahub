package me.rerere.rikkahub.data.files

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.android.Logging
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.repository.FilesRepository
import me.rerere.rikkahub.utils.exportImage
import me.rerere.rikkahub.utils.exportImageFile
import me.rerere.rikkahub.utils.getActivity
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class FilesManager internal constructor(
    private val context: Context,
    private val repository: FilesRepository,
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val fileToUri: (File) -> Uri,
    private val uriToFile: (Uri) -> File,
    private val resolveFileName: (Uri) -> String?,
    private val resolveMimeType: (Uri) -> String?,
    private val openInputStream: (Uri) -> InputStream?,
    private val buildFileName: (displayName: String?, mimeType: String?) -> String,
    private val guessFileMimeType: (File, String) -> String,
    private val documentReader: DocumentReader,
) {
    constructor(
        context: Context,
        repository: FilesRepository,
        appScope: AppScope,
        documentReader: DocumentReader,
    ) : this(
        context = context,
        repository = repository,
        appScope = appScope,
        ioDispatcher = Dispatchers.IO,
        fileToUri = { it.toUri() },
        uriToFile = { it.toFile() },
        resolveFileName = { FileUtils.getFileNameFromUri(context, it) },
        resolveMimeType = { FileUtils.getFileMimeType(context, it) },
        openInputStream = { context.contentResolver.openInputStream(it) },
        buildFileName = FileUtils::buildUuidFileName,
        guessFileMimeType = FileUtils::guessMimeType,
        documentReader = documentReader,
    )
    companion object {
        private const val TAG = "FilesManager"
    }

    suspend fun saveManagedFromUri(
        folder: String,
        uri: Uri,
        displayName: String? = null,
        mimeType: String? = null,
    ): ManagedFileEntity = withContext(Dispatchers.IO) {
        val resolvedName = displayName ?: getFileNameFromUri(uri) ?: "file"
        val resolvedMime = mimeType ?: getFileMimeType(uri) ?: "application/octet-stream"
        val target = createTargetFile(folder, resolvedName, resolvedMime)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        createManagedFileEntity(
            folder = folder,
            file = target,
            displayName = resolvedName,
            mimeType = resolvedMime,
        )
    }

    suspend fun saveManagedFromBytes(
        folder: String,
        bytes: ByteArray,
        displayName: String,
        mimeType: String = "application/octet-stream",
    ): ManagedFileEntity = withContext(Dispatchers.IO) {
        val target = createTargetFile(folder, displayName, mimeType)
        target.writeBytes(bytes)
        createManagedFileEntity(
            folder = folder,
            file = target,
            displayName = displayName,
            mimeType = mimeType,
        )
    }

    suspend fun saveManagedText(
        folder: String,
        text: String,
        displayName: String = "pasted_text.txt",
        mimeType: String = "text/plain",
    ): ManagedFileEntity = withContext(Dispatchers.IO) {
        val target = createTargetFile(folder, displayName, mimeType)
        target.writeText(text)
        createManagedFileEntity(
            folder = folder,
            file = target,
            displayName = displayName,
            mimeType = mimeType,
        )
    }

    fun observe(folder: String = FileFolders.UPLOAD): Flow<List<ManagedFileEntity>> =
        repository.listByFolder(folder)

    suspend fun list(folder: String = FileFolders.UPLOAD): List<ManagedFileEntity> =
        repository.listByFolder(folder).first()

    suspend fun get(id: Long): ManagedFileEntity? = repository.getById(id)

    suspend fun getByRelativePath(relativePath: String): ManagedFileEntity? = repository.getByPath(relativePath)

    fun getFile(entity: ManagedFileEntity): File =
        File(context.filesDir, entity.relativePath)

    suspend fun createChatFilesByContents(uris: List<Uri>): List<Uri> = importChatFiles { imported ->
        uris.mapNotNull { uri ->
            currentCoroutineContext().ensureActive()
            runCatching {
                val sourceName = getFileNameFromUri(uri) ?: uri.lastPathSegment ?: "file"
                val sourceMime = getFileMimeType(uri)
                imported.writeChatFile(sourceName, sourceMime) { file ->
                    val inputStream = openInputStream(uri) ?: error("Failed to open input stream for $uri")
                    inputStream.use { input ->
                        file.outputStream().use { output -> input.copyTo(output) }
                    }
                    sourceMime ?: guessMimeType(file, sourceName)
                }
            }.onFailure {
                if (it is CancellationException) throw it
                it.printStackTrace()
                Log.e(TAG, "createChatFilesByContents: Failed to save file from $uri", it)
                Logging.log(
                    TAG,
                    "createChatFilesByContents: Failed to save file from $uri ${it.message} | ${it.stackTraceToString()}"
                )
            }.getOrNull()
        }
    }

    fun createChatFilesByByteArrays(
        byteArrays: List<ByteArray>,
        displayName: String = "image.png",
        mimeType: String = "image/png",
    ): List<Uri> {
        val newUris = mutableListOf<Uri>()
        val dir = context.filesDir.resolve(FileFolders.UPLOAD)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        byteArrays.forEach { byteArray ->
            val fileName = buildUuidFileName(displayName = displayName, mimeType = mimeType)
            val file = dir.resolve(fileName)
            if (!file.exists()) {
                file.createNewFile()
            }
            val newUri = file.toUri()
            file.outputStream().use { outputStream ->
                outputStream.write(byteArray)
            }
            trackManagedFile(
                folder = FileFolders.UPLOAD,
                file = file,
                displayName = displayName,
                mimeType = mimeType
            )
            newUris.add(newUri)
        }
        return newUris
    }

    internal suspend fun saveGeneratedImage(bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
        val png = try {
            FileUtils.compressBitmapToPng(bitmap)
        } finally {
            bitmap.recycle()
        }
        createChatFilesByByteArrays(listOf(png)).single().toString()
    }

    suspend fun deleteChatFiles(uris: List<Uri>): Unit = withContext(ioDispatcher) {
        val relativePaths = mutableSetOf<String>()
        val files = uris.filter { it.toString().startsWith("file:") }.map(uriToFile)
        files.forEach { file ->
            getRelativePathInFilesDir(file)?.let { relativePaths.add(it) }
            if (file.exists()) {
                file.delete()
            }
        }
        documentReader.forget(files)
        if (relativePaths.isNotEmpty()) {
            appScope.launch(ioDispatcher) {
                relativePaths.forEach { path ->
                    repository.deleteByPath(path)
                }
            }
        }
    }

    suspend fun countChatFiles(): Pair<Int, Long> = withContext(Dispatchers.IO) {
        val dir = context.filesDir.resolve(FileFolders.UPLOAD)
        if (!dir.exists()) {
            return@withContext Pair(0, 0)
        }
        val files = dir.listFiles() ?: return@withContext Pair(0, 0)
        val count = files.size
        val size = files.sumOf { it.length() }
        Pair(count, size)
    }

    suspend fun createChatTextFile(text: String): UIMessagePart.Document = importChatFiles { imported ->
        val fileName = "pasted_text.txt"
        val mime = "text/plain"
        val uri = imported.writeChatFile(fileName, mime) { file ->
            file.writeText(text)
            mime
        }
        UIMessagePart.Document(url = uri.toString(), fileName = fileName, mime = mime)
    }

    private data class ImportedChatFile(
        val file: File,
        val uri: Uri,
        val displayName: String,
        val mimeType: String,
    )

    private fun MutableList<ImportedChatFile>.writeChatFile(
        displayName: String,
        mimeType: String?,
        write: (File) -> String,
    ): Uri {
        val dir = context.filesDir.resolve(FileFolders.UPLOAD)
        dir.mkdirs()
        val file = dir.resolve(buildUuidFileName(displayName, mimeType))
        try {
            val resolvedMime = write(file)
            val uri = fileToUri(file)
            add(ImportedChatFile(file, uri, displayName, resolvedMime))
            return uri
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    private suspend fun <T> importChatFiles(copyFiles: suspend (MutableList<ImportedChatFile>) -> T): T {
        val imported = mutableListOf<ImportedChatFile>()
        try {
            return withContext(ioDispatcher) {
                val result = copyFiles(imported)
                for (item in imported) {
                    ensureActive()
                    recordManagedFile(FileFolders.UPLOAD, item.file, item.displayName, item.mimeType)
                }
                result
            }
        } catch (e: Exception) {
            // withContext may discard the result even when copying and tracking already finished.
            if (imported.isNotEmpty()) {
                withContext(NonCancellable) {
                    runCatching { deleteChatFiles(imported.map { it.uri }) }
                        .onFailure { e.addSuppressed(it) }
                }
            }
            throw e
        }
    }

    fun getImagesDir(): File {
        val dir = context.filesDir.resolve("images")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun createImageFileFromBase64(base64Data: String, filePath: String): File {
        val data = if (base64Data.startsWith("data:image")) {
            base64Data.substringAfter("base64,")
        } else {
            base64Data
        }

        val byteArray = Base64.decode(data.toByteArray())
        val file = File(filePath)
        file.parentFile?.mkdirs()
        file.writeBytes(byteArray)
        return file
    }

    fun listImageFiles(): List<File> {
        val imagesDir = getImagesDir()
        return imagesDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in listOf("png", "jpg", "jpeg", "webp") }
            ?.toList()
            ?: emptyList()
    }

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun saveMessageImage(activityContext: Context, image: String) = withContext(Dispatchers.IO) {
        val activity = requireNotNull(activityContext.getActivity()) { "Activity not found" }
        when {
            image.startsWith("data:image") -> {
                val byteArray = Base64.decode(image.substringAfter("base64,").toByteArray())
                val bitmap = BitmapFactory.decodeByteArray(byteArray, 0, byteArray.size)
                activityContext.exportImage(activity, bitmap)
            }

            image.startsWith("file:") -> {
                val file = image.toUri().toFile()
                activityContext.exportImageFile(activity, file)
            }

            image.startsWith("/") -> {
                activityContext.exportImageFile(activity, File(image))
            }

            image.startsWith("http") -> {
                runCatching {
                    val url = URL(image)
                    val connection = url.openConnection() as HttpURLConnection
                    connection.connect()

                    if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                        val bitmap = BitmapFactory.decodeStream(connection.inputStream)
                        activityContext.exportImage(activity, bitmap)
                    } else {
                        Log.e(
                            TAG,
                            "saveMessageImage: Failed to download image from $image, response code: ${connection.responseCode}"
                        )
                    }
                }.getOrNull()
            }

            else -> error("Invalid image format")
        }
    }

    suspend fun syncFolder(folder: String = FileFolders.UPLOAD): SyncResult = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, folder)
        val diskFiles = if (dir.exists()) {
            dir.listFiles()?.filter { it.isFile }
                ?: return@withContext SyncResult(inserted = 0, removed = 0)
        } else {
            emptyList()
        }

        // 磁盘 -> 数据库：补录尚未登记的文件
        var inserted = 0
        val diskRelativePaths = HashSet<String>()
        diskFiles.forEach { file ->
            val relativePath = "$folder/${file.name}"
            diskRelativePaths.add(relativePath)
            val existing = repository.getByPath(relativePath)
            if (existing == null) {
                val now = System.currentTimeMillis()
                val displayName = file.name
                val mimeType = guessMimeType(file, displayName)
                repository.insert(
                    ManagedFileEntity(
                        folder = folder,
                        relativePath = relativePath,
                        displayName = displayName,
                        mimeType = mimeType,
                        sizeBytes = file.length(),
                        createdAt = file.lastModified().takeIf { it > 0 } ?: now,
                        updatedAt = now,
                    )
                )
                inserted += 1
            }
        }

        // 数据库 -> 磁盘：清理文件已不存在的孤儿记录
        var removed = 0
        repository.listByFolder(folder).first().forEach { entity ->
            if (entity.relativePath !in diskRelativePaths && !getFile(entity).isFile) {
                removed += repository.deleteByPath(entity.relativePath)
            }
        }

        SyncResult(inserted = inserted, removed = removed)
    }

    suspend fun delete(id: Long, deleteFromDisk: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val entity = repository.getById(id) ?: return@withContext false
        if (deleteFromDisk) {
            val file = getFile(entity)
            runCatching { file.delete() }
            documentReader.forget(listOf(file))
        }
        repository.deleteById(id) > 0
    }

    suspend fun deleteAll(folder: String, protectedFileNames: Set<String>): Boolean =
        deleteFolderFiles(folder, protectedFileNames, cutoffMillis = null)

    suspend fun deleteOlderThan(
        folder: String,
        cutoffMillis: Long,
        protectedFileNames: Set<String>,
    ): Boolean = deleteFolderFiles(folder, protectedFileNames, cutoffMillis)

    private suspend fun deleteFolderFiles(
        folder: String,
        protectedFileNames: Set<String>,
        cutoffMillis: Long?,
    ): Boolean = withContext(Dispatchers.IO) {
        val directory = context.filesDir.resolve(folder)
        val managedFiles = list(folder).associateBy { getFile(it) }
        val removed = mutableListOf<File>()
        try {
            deleteAttachmentFiles(
                directory,
                managedFiles,
                protectedFileNames,
                cutoffMillis,
                removeRecord = { repository.deleteById(it) },
                onRemoved = { removed.add(it) },
            )
        } finally {
            documentReader.forget(removed)
        }
    }

    private fun createTargetFile(folder: String, displayName: String, mimeType: String?): File {
        val dir = File(context.filesDir, folder)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return File(dir, FileUtils.buildUuidFileName(displayName = displayName, mimeType = mimeType))
    }

    private fun buildUuidFileName(displayName: String?, mimeType: String?): String =
        buildFileName(displayName, mimeType)

    private suspend fun createManagedFileEntity(
        folder: String,
        file: File,
        displayName: String,
        mimeType: String,
    ): ManagedFileEntity {
        val now = System.currentTimeMillis()
        return repository.insert(
            ManagedFileEntity(
                folder = folder,
                relativePath = buildRelativePath(folder, file),
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = file.length(),
                createdAt = now,
                updatedAt = now,
            )
        )
    }

    private fun trackManagedFile(folder: String, file: File, displayName: String, mimeType: String) {
        appScope.launch(ioDispatcher) { recordManagedFile(folder, file, displayName, mimeType) }
    }

    private suspend fun recordManagedFile(folder: String, file: File, displayName: String, mimeType: String) {
        try {
            if (repository.getByPath(buildRelativePath(folder, file)) == null) {
                createManagedFileEntity(folder, file, displayName, mimeType)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to track file ${file.absolutePath}", e)
            Logging.log(TAG, "Failed to track file ${file.absolutePath} ${e.message} | ${e.stackTraceToString()}")
        }
    }

    private fun buildRelativePath(folder: String, file: File): String =
        FileUtils.buildRelativePath(folder, file)

    private fun getRelativePathInFilesDir(file: File): String? =
        FileUtils.getRelativePathInFilesDir(context.filesDir, file)

    fun getFileNameFromUri(uri: Uri): String? =
        resolveFileName(uri)

    fun getFileMimeType(uri: Uri): String? =
        resolveMimeType(uri)

    private fun guessMimeType(file: File, fileName: String): String =
        guessFileMimeType(file, fileName)
}

data class SyncResult(
    val inserted: Int,
    val removed: Int,
)

object FileFolders {
    const val UPLOAD = "upload"
    const val SKILLS = "skills"
    const val BUILTIN_SKILLS = "builtin_skills"
    const val FONTS = "fonts"
    const val TOOL_OUTPUTS = "tool_outputs"
    const val MEDIA_CREATION = "media_creation"
    const val EXTENSIONS = "extensions"
    const val EXTENSIONS_KV = "extensions_kv"
    const val CARD_STATES = "card_states"
    const val CHAT_DRAFTS = "chat_drafts"
}

internal suspend fun deleteAttachmentFiles(
    directory: File,
    managedFiles: Map<File, ManagedFileEntity>,
    protectedFileNames: Set<String>,
    cutoffMillis: Long?,
    removeRecord: suspend (Long) -> Unit,
    onRemoved: (File) -> Unit = {},
): Boolean {
    val files = directory.listFiles()?.filter(File::isFile)
        ?: if (directory.exists()) return false else emptyList()
    var allDeleted = true
    for (file in files.toSet() + managedFiles.keys) {
        if (file.name in protectedFileNames) continue
        val managedFile = managedFiles[file]
        if (cutoffMillis != null && (managedFile?.createdAt ?: file.lastModified()) >= cutoffMillis) continue
        if (!file.exists() || (file.isFile && runCatching { file.delete() }.getOrDefault(false))) {
            onRemoved(file)
            if (managedFile != null) removeRecord(managedFile.id)
        } else {
            allDeleted = false
        }
    }
    return allDeleted
}

suspend fun FilesManager.saveUploadFromUri(
    uri: Uri,
    displayName: String? = null,
    mimeType: String? = null,
): ManagedFileEntity = saveManagedFromUri(
    folder = FileFolders.UPLOAD,
    uri = uri,
    displayName = displayName,
    mimeType = mimeType,
)

suspend fun FilesManager.saveUploadFromBytes(
    bytes: ByteArray,
    displayName: String,
    mimeType: String = "application/octet-stream",
): ManagedFileEntity = saveManagedFromBytes(
    folder = FileFolders.UPLOAD,
    bytes = bytes,
    displayName = displayName,
    mimeType = mimeType,
)

suspend fun FilesManager.saveUploadText(
    text: String,
    displayName: String = "pasted_text.txt",
    mimeType: String = "text/plain",
): ManagedFileEntity = saveManagedText(
    folder = FileFolders.UPLOAD,
    text = text,
    displayName = displayName,
    mimeType = mimeType,
)
