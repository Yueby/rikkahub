package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.Serializable

@Serializable
data class EnhancementSetting(
    val enableToolResultTruncation: Boolean = true,
    val enableTransientContextPruning: Boolean = false,
    val enablePromptCacheDiagnostics: Boolean = true,
    val enableAntiEmptyResponse: Boolean = false,
    val enableProxyReplyFix: Boolean = false,
    val enableSystemPromptInChat: Boolean = false,
    val enablePrefixStabilization: Boolean = true,
    val enableMemoryPreRecall: Boolean = false,
)
