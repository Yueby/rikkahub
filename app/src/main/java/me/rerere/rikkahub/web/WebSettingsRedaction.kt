package me.rerere.rikkahub.web

import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.QuotaQuery
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting

private val SENSITIVE_HEADER_KEYWORDS = listOf(
    "auth",
    "token",
    "key",
    "secret",
    "cookie",
    "pass",
    "cred",
    "sig",
)

private fun isSensitiveHeaderName(name: String): Boolean {
    val normalized = name.trim().lowercase()
    return SENSITIVE_HEADER_KEYWORDS.any { keyword -> normalized.contains(keyword) }
}

private fun List<CustomHeader>.redactSensitiveHeaders(): List<CustomHeader> = map { header ->
    if (isSensitiveHeaderName(header.name)) header.copy(value = "") else header
}

private fun ProviderSetting.redactForWeb(): ProviderSetting {
    val redactedHeaders = customHeaders.redactSensitiveHeaders()
    val emptyQuotaQuery = QuotaQuery(headers = emptyList())
    return when (this) {
        is ProviderSetting.OpenAI -> copy(
            apiKey = "",
            customHeaders = redactedHeaders,
            quotaQuery = emptyQuotaQuery,
        )

        is ProviderSetting.Google -> copy(
            apiKey = "",
            privateKey = "",
            serviceAccountEmail = "",
            customHeaders = redactedHeaders,
            quotaQuery = emptyQuotaQuery,
        )

        is ProviderSetting.Claude -> copy(
            apiKey = "",
            customHeaders = redactedHeaders,
            quotaQuery = emptyQuotaQuery,
        )

        is ProviderSetting.ChatGPT -> copy(
            credential = null,
            registration = null,
            customHeaders = redactedHeaders,
        )

        is ProviderSetting.Grok -> copy(
            credential = null,
            customHeaders = redactedHeaders,
        )
    }
}

private fun McpServerConfig.redactForWeb(): McpServerConfig = clone(
    commonOptions = commonOptions.copy(
        headers = emptyList(),
        oauth = null,
    )
)

private fun MediaGenerationProviderSetting.redactForWeb(): MediaGenerationProviderSetting = copyProvider(
    apiKey = "",
    customHeaders = emptyList(),
)

private fun TTSProviderSetting.redactForWeb(): TTSProviderSetting = when (this) {
    is TTSProviderSetting.OpenAI -> copy(apiKey = "")
    is TTSProviderSetting.Gemini -> copy(apiKey = "")
    is TTSProviderSetting.SystemTTS -> this
    is TTSProviderSetting.MiniMax -> copy(apiKey = "")
    is TTSProviderSetting.Qwen -> copy(apiKey = "")
    is TTSProviderSetting.Groq -> copy(apiKey = "")
    is TTSProviderSetting.XAI -> copy(apiKey = "")
    is TTSProviderSetting.MiMo -> copy(apiKey = "")
    is TTSProviderSetting.ElevenLabs -> copy(apiKey = "")
    is TTSProviderSetting.Step -> copy(apiKey = "")
    is TTSProviderSetting.FishAudio -> copy(apiKey = "")
    is TTSProviderSetting.Volcengine -> copy(apiKey = "")
    is TTSProviderSetting.DeepSeek -> copy(apiKey = "")
}

private fun ASRProviderSetting.redactForWeb(): ASRProviderSetting = when (this) {
    is ASRProviderSetting.OpenAIRealtime -> copy(apiKey = "")
    is ASRProviderSetting.DashScope -> copy(apiKey = "")
    is ASRProviderSetting.Volcengine -> copy(apiKey = "")
    is ASRProviderSetting.MiMo -> copy(apiKey = "")
    is ASRProviderSetting.Step -> copy(apiKey = "")
    is ASRProviderSetting.DeepSeek -> copy(apiKey = "")
}

private fun SearchServiceOptions.redactForWeb(): SearchServiceOptions = when (this) {
    is SearchServiceOptions.BingLocalOptions -> this
    is SearchServiceOptions.ZhipuOptions -> copy(apiKey = "")
    is SearchServiceOptions.DoubaoOptions -> copy(apiKey = "")
    is SearchServiceOptions.TavilyOptions -> copy(apiKey = "")
    is SearchServiceOptions.ExaOptions -> copy(apiKey = "")
    is SearchServiceOptions.SearXNGOptions -> copy(username = "", password = "")
    is SearchServiceOptions.LinkUpOptions -> copy(apiKey = "")
    is SearchServiceOptions.BraveOptions -> copy(apiKey = "")
    is SearchServiceOptions.MetasoOptions -> copy(apiKey = "")
    is SearchServiceOptions.OllamaOptions -> copy(apiKey = "")
    is SearchServiceOptions.PerplexityOptions -> copy(apiKey = "")
    is SearchServiceOptions.FirecrawlOptions -> copy(apiKey = "")
    is SearchServiceOptions.JinaOptions -> copy(apiKey = "")
    is SearchServiceOptions.BochaOptions -> copy(apiKey = "")
    is SearchServiceOptions.RikkaHubOptions -> copy(apiKey = "")
    is SearchServiceOptions.GrokOptions -> copy(apiKey = "")
    is SearchServiceOptions.TinyfishOptions -> copy(apiKey = "")
    is SearchServiceOptions.SerperOptions -> copy(apiKey = "")
    is SearchServiceOptions.DeepSeekOptions -> copy(apiKey = "")
    is SearchServiceOptions.KimiOptions -> copy(apiKey = "")
    is SearchServiceOptions.AnySearchOptions -> copy(apiKey = "")
    is SearchServiceOptions.CustomJsOptions -> this
}

/**
 * 清除所有敏感凭据与密钥后供 Web SSE 事件流推送，同时保留内置 Web UI 所需的全部非敏感字段。
 */
internal fun Settings.redactedForWeb(): Settings = copy(
    networkSetting = networkSetting.copy(
        proxyUsername = "",
        proxyPassword = "",
    ),
    providers = providers.map { it.redactForWeb() },
    chatGPTRegistrations = emptyList(),
    assistants = assistants.map { assistant ->
        assistant.copy(customHeaders = assistant.customHeaders.redactSensitiveHeaders())
    },
    searchServices = searchServices.map { it.redactForWeb() },
    mcpServers = mcpServers.map { it.redactForWeb() },
    webDavConfig = WebDavConfig(),
    s3Config = S3Config(),
    uploadS3Config = S3Config(),
    mediaGenerationProviders = mediaGenerationProviders.map { it.redactForWeb() },
    ttsProviders = ttsProviders.map { it.redactForWeb() },
    asrProviders = asrProviders.map { it.redactForWeb() },
    webServerAccessPassword = "",
)
