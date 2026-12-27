package me.rerere.rikkahub.utils

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.common.http.await
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.enhancement.distribution.ExDistributionConfig
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import android.provider.Settings as AndroidSettings

private val releaseJson = Json { ignoreUnknownKeys = true }
private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private const val UPDATE_CACHE_DIR = "updates"
private const val PROGRESS_EMIT_INTERVAL_MS = 80L
private const val MAX_DOWNLOAD_REDIRECTS = 5
private val exTagPattern = Regex("""(?:ex-)?v?(\d+)\.(\d+)\.(\d+)-ex\.(\d+)""")
private val sha256Pattern = Regex("sha256:[0-9a-f]{64}")

sealed interface ManualUpdateCheckResult {
    data class UpdateAvailable(val info: UpdateInfo) : ManualUpdateCheckResult
    data class UpToDate(val currentVersion: String, val latestVersion: String?) : ManualUpdateCheckResult
    data class Failed(val message: String) : ManualUpdateCheckResult
}

sealed interface UpdateDownloadState {
    val download: UpdateDownload?
        get() = null

    data object Idle : UpdateDownloadState

    data class Downloading(
        override val download: UpdateDownload,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : UpdateDownloadState {
        val progress: Float?
            get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else null
    }

    data class ReadyToInstall(
        override val download: UpdateDownload,
        val filePath: String,
        val completionId: Long,
        val fromCache: Boolean,
    ) : UpdateDownloadState

    data class Failed(
        override val download: UpdateDownload,
        val message: String,
    ) : UpdateDownloadState
}

sealed interface ApkInstallLaunchResult {
    data object Launched : ApkInstallLaunchResult
    data object PermissionRequired : ApkInstallLaunchResult
    data object FileMissing : ApkInstallLaunchResult
    data class Failed(val message: String) : ApkInstallLaunchResult
}

class UpdateChecker(
    client: OkHttpClient,
    private val appScope: AppScope,
) {
    private val downloadClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val _updateState = MutableStateFlow<UiState<UpdateInfo>>(UiState.Loading)
    private val backgroundCheck = appScope.launch(start = CoroutineStart.LAZY) { checkUpdate() }
    val updateState: StateFlow<UiState<UpdateInfo>> = _updateState
        .onSubscription { backgroundCheck.start() }
        .stateIn(appScope, SharingStarted.Lazily, UiState.Loading)

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    private val downloadLock = Any()
    private val downloadGeneration = AtomicLong(0L)
    private var lastAutoInstallId = 0L
    private var downloadJob: Job? = null
    private var activeCall: Call? = null

    /**
     * 要展示给用户的更新状态：Play 版、设置还没加载完、用户暂时关闭了更新提醒时都不检查，保持 Loading。
     */
    fun visibleUpdateState(settings: Flow<Settings>): Flow<UiState<UpdateInfo>> = settings
        .map { settings ->
            ExDistributionConfig.ENABLE_UPDATE_CHECK &&
                !BuildConfig.IS_PLAY_STORE &&
                !settings.init &&
                settings.displaySetting.updateCheckDisabledUntilEpochMillis <= System.currentTimeMillis()
        }
        .distinctUntilChanged()
        .flatMapLatest { enabled ->
            if (enabled) updateState else flowOf(UiState.Loading)
        }

    private data class ReleaseCheck(val latestVersion: String, val info: UpdateInfo? = null)

    private suspend fun fetchRelease(): ReleaseCheck? {
        if (BuildConfig.IS_PLAY_STORE || !ExDistributionConfig.ENABLE_UPDATE_CHECK) return null
        openAssetResponse(ExDistributionConfig.UPDATE_MANIFEST_URL).use { response ->
            if (response.code == 200) {
                val info = parseUpdateManifest(response.body.string())
                return ReleaseCheck(info.version, info)
            }
            if (response.code != 404) throw IOException("HTTP ${response.code}")
        }

        // Releases predating update.json can only confirm that no upgrade is needed.
        val request = Request.Builder()
            .url(ExDistributionConfig.LATEST_RELEASE_URL)
            .head()
            .header("User-Agent", "RikkaHub-Ex/${BuildConfig.VERSION_NAME}")
            .build()
        return downloadClient.newCall(request).await().use { response ->
            if (response.code != 302) throw IOException("HTTP ${response.code}")
            val location = response.headers("Location").singleOrNull()
                ?: throw IOException("Invalid latest release redirect")
            val prefix = "${ExDistributionConfig.REPO_URL}/releases/tag/"
            val pathPrefix = URI(prefix).path
            val tag = when {
                location.startsWith(prefix) -> location.removePrefix(prefix)
                location.startsWith(pathPrefix) -> location.removePrefix(pathPrefix)
                else -> throw IOException("Invalid latest release redirect")
            }
            val version = requireExVersion(tag)
            if (Version(version) > Version(requireExVersion(BuildConfig.VERSION_NAME))) {
                throw IOException("Missing update.json for $tag")
            }
            ReleaseCheck(version)
        }
    }

    private suspend fun checkUpdate() = withContext(Dispatchers.IO) {
        try {
            if (_updateState.value == UiState.Loading) {
                fetchRelease()?.info?.let { _updateState.compareAndSet(UiState.Loading, UiState.Success(it)) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // A failed connection or HTTP request should not show an error in the drawer.
        } catch (e: Exception) {
            _updateState.compareAndSet(UiState.Loading, UiState.Error(e))
        }
    }

    suspend fun checkNow(context: Context? = null): ManualUpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val current = BuildConfig.VERSION_NAME
            val release = fetchRelease()
            if (release?.info != null && Version(release.latestVersion) > Version(current)) {
                ManualUpdateCheckResult.UpdateAvailable(release.info)
            } else {
                ManualUpdateCheckResult.UpToDate(current, release?.latestVersion)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ManualUpdateCheckResult.Failed(
                e.message ?: context?.getString(R.string.ex_update_unknown_error) ?: "Unknown error",
            )
        }
    }

    fun downloadUpdate(
        context: Context,
        download: UpdateDownload,
        forceRedownload: Boolean = false,
    ) {
        startDownload(context, download, forceRedownload)
    }

    fun startDownload(
        context: Context,
        download: UpdateDownload,
        forceRedownload: Boolean = false,
    ) {
        val appContext = context.applicationContext
        val updatesDir = File(appContext.cacheDir, UPDATE_CACHE_DIR)
        startDownloadInto(updatesDir, download, forceRedownload, context = appContext) { file ->
            validateApkArchive(appContext, file)
        }
    }

    internal fun startDownloadInto(
        updatesDir: File,
        download: UpdateDownload,
        forceRedownload: Boolean = false,
        allowInsecureLoopback: Boolean = false,
        context: Context? = null,
        validateArchive: (File) -> Boolean,
    ): Job {
        synchronized(downloadLock) {
            if (BuildConfig.IS_PLAY_STORE) return Job().apply { complete() }
            val runId = downloadGeneration.incrementAndGet()
            activeCall?.cancel()
            activeCall = null
            downloadJob?.cancel()
            _downloadState.value = UpdateDownloadState.Downloading(download, 0L, download.sizeBytes)
            val job = appScope.launch(Dispatchers.IO) {
                executeDownload(
                    runId = runId,
                    updatesDir = updatesDir,
                    download = download,
                    forceRedownload = forceRedownload,
                    allowInsecureLoopback = allowInsecureLoopback,
                    context = context,
                    validateArchive = validateArchive,
                )
            }
            downloadJob = job
            return job
        }
    }

    fun cancelDownload() {
        synchronized(downloadLock) {
            downloadGeneration.incrementAndGet()
            activeCall?.cancel()
            activeCall = null
            downloadJob?.cancel()
            downloadJob = null
            if (_downloadState.value is UpdateDownloadState.Downloading) {
                _downloadState.value = UpdateDownloadState.Idle
            }
        }
    }

    fun resetDownloadState(): Unit = synchronized(downloadLock) {
        if (_downloadState.value !is UpdateDownloadState.Downloading) {
            _downloadState.value = UpdateDownloadState.Idle
        }
    }

    internal fun currentReadyDownloadId(): Long =
        (_downloadState.value as? UpdateDownloadState.ReadyToInstall)?.completionId ?: 0L

    internal fun claimAutoInstall(info: UpdateInfo, ready: UpdateDownloadState.ReadyToInstall, afterId: Long): Boolean =
        synchronized(downloadLock) {
            if (_downloadState.value != ready || !info.matchesDownload(ready.download) ||
                ready.fromCache || ready.completionId <= maxOf(afterId, lastAutoInstallId)
            ) {
                return@synchronized false
            }
            lastAutoInstallId = ready.completionId
            true
        }

    private suspend fun executeDownload(
        runId: Long,
        updatesDir: File,
        download: UpdateDownload,
        forceRedownload: Boolean,
        allowInsecureLoopback: Boolean,
        context: Context?,
        validateArchive: (File) -> Boolean,
    ) {
        val assetKey = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest("${download.releaseTag}\n${download.url}".toByteArray()),
        )
        val fileName = "$assetKey-${sanitizeUpdateApkFileName(download.name)}"
        val targetFile = File(updatesDir, fileName)
        val partFile = File(updatesDir, "$fileName.$runId.part")

        try {
            if (!isAllowedDownloadUrl(download.url, allowInsecureLoopback)) {
                throw IOException(
                    context?.getString(R.string.ex_update_github_https_required)
                        ?: "Only HTTPS links to GitHub installers are allowed",
                )
            }

            if (!updatesDir.isDirectory && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
                throw IOException(
                    context?.getString(R.string.ex_update_cache_directory_failed)
                        ?: "Couldn’t create the update cache folder",
                )
            }

            if (!forceRedownload && isReusableApk(targetFile, download, validateArchive)) {
                updateDownloadStateIfCurrent(
                    runId,
                    UpdateDownloadState.ReadyToInstall(download, targetFile.absolutePath, runId, fromCache = true),
                )
                return
            }

            openAssetResponse(download.url, runId, allowInsecureLoopback, context).use { response ->
                if (!response.isSuccessful) {
                    throw IOException(
                        context?.getString(R.string.ex_update_http_error, response.code)
                            ?: "The download server returned HTTP ${response.code}",
                    )
                }
                val body = response.body
                val headerLength = body.contentLength().takeIf { it > 0L } ?: -1L
                val totalBytes = when {
                    headerLength > 0L -> headerLength
                    download.sizeBytes > 0L -> download.sizeBytes
                    else -> -1L
                }

                var bytesWritten = 0L
                var lastEmitTime = 0L
                val buffer = ByteArray(64 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            bytesWritten += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= PROGRESS_EMIT_INTERVAL_MS ||
                                (totalBytes > 0L && bytesWritten >= totalBytes)) {
                                lastEmitTime = now
                                updateDownloadStateIfCurrent(
                                    runId,
                                    UpdateDownloadState.Downloading(
                                        download = download,
                                        bytesDownloaded = bytesWritten,
                                        totalBytes = totalBytes,
                                    ),
                                )
                            }
                        }
                        output.fd.sync()
                    }
                }

                if (bytesWritten <= 0L) {
                    throw IOException(
                        context?.getString(R.string.ex_update_empty_package) ?: "The downloaded update is empty",
                    )
                }
                if (headerLength > 0L && bytesWritten != headerLength) {
                    val received = formatAssetSize(bytesWritten)
                    val expected = formatAssetSize(headerLength)
                    throw IOException(
                        context?.getString(R.string.ex_update_incomplete_download, received, expected)
                            ?: "Incomplete download ($received of $expected received)",
                    )
                }
                if (download.sizeBytes > 0L && bytesWritten != download.sizeBytes) {
                    throw IOException(
                        context?.getString(R.string.ex_update_size_mismatch)
                            ?: "The installer size doesn’t match the release",
                    )
                }
                if (!isReusableApk(partFile, download, validateArchive)) {
                    throw IOException(
                        context?.getString(R.string.ex_update_invalid_apk)
                            ?: "Couldn’t verify the APK format, package name, or signature",
                    )
                }

                synchronized(downloadLock) {
                    if (downloadGeneration.get() != runId) return
                    Files.move(partFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    cleanupStaleUpdateFiles(updatesDir, targetFile.name)
                    _downloadState.value = UpdateDownloadState.ReadyToInstall(
                        download,
                        targetFile.absolutePath,
                        runId,
                        fromCache = false,
                    )
                }
            }
        } catch (e: CancellationException) {
            updateDownloadStateIfCurrent(runId, UpdateDownloadState.Idle)
            throw e
        } catch (e: Exception) {
            val message = e.message?.takeIf { it.isNotBlank() }
                ?: context?.getString(R.string.ex_update_download_error)
                ?: "Download failed. Check your connection or proxy settings and try again."
            updateDownloadStateIfCurrent(
                runId,
                UpdateDownloadState.Failed(download, message),
            )
        } finally {
            partFile.delete()
            synchronized(downloadLock) {
                if (downloadGeneration.get() == runId) {
                    activeCall = null
                    downloadJob = null
                }
            }
        }
    }

    private fun updateDownloadStateIfCurrent(runId: Long, state: UpdateDownloadState): Unit = synchronized(
        downloadLock
    ) {
        if (downloadGeneration.get() == runId) {
            _downloadState.value = state
        }
    }

    private suspend fun openAssetResponse(
        url: String,
        runId: Long? = null,
        allowInsecureLoopback: Boolean = false,
        context: Context? = null,
    ): Response {
        var nextUrl = url
        val accept = if (runId == null) "application/json, */*" else "application/octet-stream, $APK_MIME_TYPE, */*"
        repeat(MAX_DOWNLOAD_REDIRECTS + 1) { hop ->
            if (!isAllowedDownloadUrl(nextUrl, allowInsecureLoopback)) {
                throw IOException(
                    context?.getString(R.string.ex_update_github_https_required)
                        ?: "Only HTTPS links to GitHub installers are allowed",
                )
            }
            val request = Request.Builder()
                .url(nextUrl)
                .header("Accept", accept)
                .header("User-Agent", "RikkaHub-Ex/${BuildConfig.VERSION_NAME}")
                .build()
            val call = downloadClient.newCall(request)
            if (runId != null) {
                synchronized(downloadLock) {
                    if (downloadGeneration.get() != runId) throw CancellationException()
                    activeCall = call
                }
            }
            val response = call.await()
            if (response.code !in setOf(301, 302, 303, 307, 308)) return response
            nextUrl = response.use {
                if (hop == MAX_DOWNLOAD_REDIRECTS) {
                    throw IOException(
                        context?.getString(R.string.ex_update_redirect_limit)
                            ?: "The download link redirected too many times",
                    )
                }
                val location = it.header("Location") ?: throw IOException(
                    context?.getString(R.string.ex_update_redirect_missing_location)
                        ?: "The download redirect is missing its destination",
                )
                request.url.resolve(location)?.toString() ?: throw IOException(
                    context?.getString(R.string.ex_update_invalid_redirect) ?: "Invalid download redirect",
                )
            }
        }
        error("Download redirect limit was not enforced")
    }

    fun installApk(context: Context, ready: UpdateDownloadState.ReadyToInstall): ApkInstallLaunchResult {
        if (BuildConfig.IS_PLAY_STORE || _downloadState.value != ready) return ApkInstallLaunchResult.FileMissing
        val apkFile = File(ready.filePath)
        if (!apkFile.exists() || !apkFile.isFile || !hasApkZipHeader(apkFile)) {
            _downloadState.compareAndSet(ready, UpdateDownloadState.Idle)
            return ApkInstallLaunchResult.FileMissing
        }

        return runCatching {
            if (!context.packageManager.canRequestPackageInstalls()) {
                val settingsIntent = Intent(
                    AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                return ApkInstallLaunchResult.PermissionRequired
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, APK_MIME_TYPE)
                clipData = ClipData.newRawUri(apkFile.name, apkUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            ApkInstallLaunchResult.Launched
        }.getOrElse { error ->
            ApkInstallLaunchResult.Failed(error.message ?: context.getString(R.string.ex_update_installer_unavailable))
        }
    }
}

internal fun sanitizeUpdateApkFileName(rawName: String): String {
    val baseName = rawName
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .trim('.')
        .ifEmpty { "rikkahub-ex-update.apk" }
    return if (baseName.endsWith(".apk", ignoreCase = true)) baseName else "$baseName.apk"
}

internal fun isAllowedDownloadUrl(url: String, allowInsecureLoopback: Boolean = false): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    if (uri.rawUserInfo != null) return false
    if (allowInsecureLoopback && scheme == "http" && (host == "127.0.0.1" || host == "localhost")) return true
    return scheme == "https" &&
        (host == "github.com" || host.endsWith(".githubusercontent.com"))
}

internal fun hasApkZipHeader(file: File): Boolean {
    if (!file.exists() || file.length() < 4L) return false
    return runCatching {
        RandomAccessFile(file, "r").use { raf ->
            raf.read() == 0x50 && raf.read() == 0x4B && raf.read() == 0x03 && raf.read() == 0x04
        }
    }.getOrDefault(false)
}

private suspend fun isReusableApk(file: File, download: UpdateDownload, validateArchive: (File) -> Boolean): Boolean {
    if (!file.isFile || !hasApkZipHeader(file)) return false
    if (download.sizeBytes > 0L && file.length() != download.sizeBytes) return false
    if (download.digest != null) {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
            }
        }
        if ("sha256:${hash.digest().toHexString()}" != download.digest) return false
    }
    return validateArchive(file)
}

private fun cleanupStaleUpdateFiles(updatesDir: File, keepName: String) {
    updatesDir.listFiles()
        ?.filter { it.isFile && it.name != keepName && it.extension.equals("apk", ignoreCase = true) }
        ?.forEach { it.delete() }
}

@Suppress("DEPRECATION")
private fun validateApkArchive(context: Context, file: File): Boolean {
    val flags = if (Build.VERSION.SDK_INT >= 28) {
        // Some Android versions gate archive certificate collection on the legacy flag.
        PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    } else {
        PackageManager.GET_SIGNATURES
    }
    val packageManager = context.packageManager
    val archive = packageManager.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
    val archiveSigners = archive.signingDigests()
    if (archiveSigners.isEmpty()) return false
    if (archive.packageName != context.packageName) {
        return BuildConfig.DEBUG && context.packageName == "me.rerere.rikkahub.ex.debug" &&
            archive.packageName == "me.rerere.rikkahub.ex"
    }
    return archiveSigners == packageManager.getPackageInfo(context.packageName, flags).signingDigests()
}

@Suppress("DEPRECATION")
private fun PackageInfo.signingDigests(): Set<String> {
    val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val digest = MessageDigest.getInstance("SHA-256")
    return signers.orEmpty().mapTo(mutableSetOf()) { signature ->
        Base64.getEncoder().encodeToString(digest.digest(signature.toByteArray()))
    }
}

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    @SerialName("published_at") val publishedAt: String? = null,
    val body: String? = null,
    val draft: Boolean? = null,
    val prerelease: Boolean? = null,
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

@Serializable
private data class GitHubReleaseAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long,
    val digest: String? = null,
)

private fun requireExVersion(tag: String): String {
    val match = exTagPattern.matchEntire(tag)
    if (match == null || match.groupValues.drop(1).any { it.toIntOrNull() == null }) {
        throw IOException("Invalid Ex release tag")
    }
    return tag.removePrefix("ex-").removePrefix("v")
}

private fun parseUpdateManifest(jsonText: String): UpdateInfo {
    val release = releaseJson.decodeFromString<GitHubRelease>(jsonText)
    val version = requireExVersion(release.tagName)
    require(release.draft == false && release.prerelease == false && release.body != null) {
        "Invalid release metadata in update.json"
    }
    Instant.parse(requireNotNull(release.publishedAt) { "Missing published_at in update.json" })
    val names = setOf("RikkaHub-Ex-$version-arm64-v8a.apk", "RikkaHub-Ex-$version-universal.apk")
    require(release.assets.size == names.size && release.assets.map { it.name }.toSet() == names) {
        "Invalid APK list in update.json"
    }
    for (asset in release.assets) {
        val url = "${ExDistributionConfig.REPO_URL}/releases/download/${release.tagName}/${asset.name}"
        require(asset.size > 0 && sha256Pattern.matches(asset.digest.orEmpty()) && asset.url == url) {
            "Invalid APK metadata in update.json"
        }
    }
    return release.toUpdateInfo(Build.SUPPORTED_ABIS.orEmpty().toList())
}

internal fun parseGitHubRelease(
    jsonText: String,
    supportedAbis: List<String> = Build.SUPPORTED_ABIS.orEmpty().toList(),
): UpdateInfo? {
    val release = releaseJson.decodeFromString<GitHubRelease>(jsonText)
    if (release.publishedAt == null || release.draft == true || release.prerelease == true) return null
    return release.toUpdateInfo(supportedAbis)
}

private fun GitHubRelease.toUpdateInfo(supportedAbis: List<String>): UpdateInfo {
    val downloads = assets
        .filter { it.name.endsWith(".apk", ignoreCase = true) }
        .sortedBy { asset ->
            val abiIndex = supportedAbis.indexOfFirst { asset.name.contains(it, ignoreCase = true) }
            when {
                abiIndex >= 0 -> abiIndex
                asset.name.contains("universal", ignoreCase = true) -> supportedAbis.size
                else -> supportedAbis.size + 1
            }
        }
        .map { asset ->
            UpdateDownload(
                name = asset.name,
                url = asset.url,
                size = formatAssetSize(asset.size),
                sizeBytes = asset.size,
                releaseTag = tagName,
                digest = asset.digest,
            )
        }

    return UpdateInfo(
        version = tagName.removePrefix("ex-").removePrefix("v"),
        publishedAt = requireNotNull(publishedAt),
        changelog = body.orEmpty(),
        downloads = downloads,
    )
}

internal fun formatAssetSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Serializable
data class UpdateDownload(
    val name: String,
    val url: String,
    val size: String,
    val sizeBytes: Long = -1L,
    val releaseTag: String = "",
    val digest: String? = null,
)

@Serializable
data class UpdateInfo(
    val version: String,
    val publishedAt: String,
    val changelog: String,
    val downloads: List<UpdateDownload>
)

internal fun UpdateInfo.matchesDownload(download: UpdateDownload): Boolean =
    downloads.any { it.releaseTag == download.releaseTag && it.url == download.url && it.digest == download.digest }

/**
 * 版本号值类，封装版本号字符串并提供比较功能
 *
 * 支持完整的 SemVer 规范：MAJOR.MINOR.PATCH[-prerelease][+build]
 * - 预发布版本优先级低于正式版：1.0.0-alpha < 1.0.0
 * - 预发布标识符按段逐个比较：数字按数值比较，字符串按字典序比较
 * - 预发布标识符优先级：alpha < beta < rc（通过字典序自然满足）
 * - build metadata（+号后面的部分）不影响优先级比较
 */
@JvmInline
value class Version(val value: String) : Comparable<Version> {

    private fun parse(): ParsedVersion {
        // 去掉 build metadata（+号后面的部分）
        val withoutBuild = value.split("+").first()
        // 分离主版本号和预发布标识符
        val hyphenIndex = withoutBuild.indexOf('-')
        val (coreStr, prereleaseStr) = if (hyphenIndex >= 0) {
            withoutBuild.substring(0, hyphenIndex) to withoutBuild.substring(hyphenIndex + 1)
        } else {
            withoutBuild to null
        }
        val core = coreStr.split(".").map { it.toIntOrNull() ?: 0 }
        val prerelease = prereleaseStr?.split(".")
        return ParsedVersion(core, prerelease)
    }

    override fun compareTo(other: Version): Int {
        val a = this.parse()
        val b = other.parse()

        // 先比较主版本号
        val maxLen = maxOf(a.core.size, b.core.size)
        for (i in 0 until maxLen) {
            val ap = if (i < a.core.size) a.core[i] else 0
            val bp = if (i < b.core.size) b.core[i] else 0
            if (ap != bp) return ap.compareTo(bp)
        }

        // 主版本号相同时比较预发布标识符
        // 有预发布标识符的版本优先级低于没有的：1.0.0-alpha < 1.0.0
        return when {
            a.prerelease == null && b.prerelease == null -> 0
            a.prerelease != null && b.prerelease == null -> -1
            a.prerelease == null && b.prerelease != null -> 1
            else -> comparePrerelease(a.prerelease!!, b.prerelease!!)
        }
    }

    companion object {
        fun compare(version1: String, version2: String): Int {
            return Version(version1).compareTo(Version(version2))
        }

        private fun comparePrerelease(a: List<String>, b: List<String>): Int {
            val maxLen = maxOf(a.size, b.size)
            for (i in 0 until maxLen) {
                // 字段少的优先级更低：1.0.0-alpha < 1.0.0-alpha.1
                if (i >= a.size) return -1
                if (i >= b.size) return 1

                val aNum = a[i].toIntOrNull()
                val bNum = b[i].toIntOrNull()

                val cmp = when {
                    // 都是字：按数值比较
                    aNum != null && bNum != null -> aNum.compareTo(bNum)
                    // 数字优先级低于字符串
                    aNum != null -> -1
                    bNum != null -> 1
                    // 都是字符串：按字典序比较
                    else -> a[i].compareTo(b[i])
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}

private data class ParsedVersion(
    val core: List<Int>,
    val prerelease: List<String>?,
)

// 扩展操作符函数，使比较更直观
operator fun String.compareTo(other: Version): Int = Version(this).compareTo(other)
operator fun Version.compareTo(other: String): Int = this.compareTo(Version(other))
