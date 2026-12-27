package me.rerere.rikkahub.enhancement.distribution

import me.rerere.rikkahub.BuildConfig

/**
 * RikkaHub Ex 独立共存版分发与隔离配置。
 *
 * 集中放置与上游官方版差异化的标识、默认端口和备份前缀，
 * 避免伪装 IS_PLAY_STORE 导致误关 phone_use 与工作区存储挂载。
 */
object ExDistributionConfig {
    const val ENABLE_UPDATE_CHECK = true
    const val UPDATE_GITHUB_REPO = "Yueby/rikkahub"
    const val REPO_URL = "https://github.com/$UPDATE_GITHUB_REPO"
    const val LICENSE_URL = "$REPO_URL/blob/master/LICENSE"
    const val LATEST_RELEASE_URL = "$REPO_URL/releases/latest"
    const val UPDATE_MANIFEST_URL = "$LATEST_RELEASE_URL/download/update.json"
    const val DEFAULT_BACKUP_PREFIX = "rikkahub_ex_backups"
    const val DEFAULT_WEB_SERVER_PORT = 8081
    const val DEFAULT_NSD_SERVICE_NAME = "rikkahub-ex"

    val ACTION_TRANSLATE = "${BuildConfig.APPLICATION_ID}.action.TRANSLATE"
    val ACTION_MEDIA_CREATION = "${BuildConfig.APPLICATION_ID}.action.MEDIA_CREATION"
    val ACTION_WEB_SERVER_START = "${BuildConfig.APPLICATION_ID}.action.WEB_SERVER_START"
    val ACTION_WEB_SERVER_STOP = "${BuildConfig.APPLICATION_ID}.action.WEB_SERVER_STOP"
    val ACTION_MEDIA_CREATION_ACQUIRE = "${BuildConfig.APPLICATION_ID}.action.MEDIA_CREATION_ACQUIRE"
    val ACTION_MEDIA_CREATION_RELEASE = "${BuildConfig.APPLICATION_ID}.action.MEDIA_CREATION_RELEASE"
}
