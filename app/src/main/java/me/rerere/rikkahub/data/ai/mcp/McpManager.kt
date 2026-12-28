package me.rerere.rikkahub.data.ai.mcp

import android.content.Context
import androidx.core.net.toUri
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import mcp4k.client.Client
import mcp4k.types.CallToolResult
import mcp4k.types.ImageContent
import mcp4k.types.TextContent
import me.rerere.ai.ui.UIMessagePart
import me.rerere.oauth.CustomTabsOAuthAuthorizationLauncher
import me.rerere.oauth.OAuthAuthorizationLauncher
import me.rerere.oauth.OAuthHttpClient
import me.rerere.oauth.OAuthLoopbackCallbackServer
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromBytes
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

/**
 * MCP 子系统的公共入口。
 *
 * 这里仅协调配置、OAuth、连接注册表与 UI 内容转换；单个服务器的连接状态机由
 * [McpSessionRegistry] 管理，OAuth 协议细节由 [McpOAuthCoordinator] 管理。
 */
class McpManager(
    private val settingsStore: SettingsStore,
    private val appScope: AppScope,
    private val filesManager: FilesManager,
) {
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followSslRedirects(true)
        .followRedirects(true)
        .build()

    private val httpClient = HttpClient(OkHttp) {
        engine {
            preconfigured = okHttpClient
        }
    }

    private val oauthPublicOkHttpClient = buildMcpOAuthPublicOkHttpClient(okHttpClient)
    private val oauthLoopbackOkHttpClient = buildMcpOAuthLoopbackOkHttpClient(okHttpClient)

    private val statusStore = McpStatusStore()
    private val oauthCallbackServer = OAuthLoopbackCallbackServer(
        port = MCP_OAUTH_CALLBACK_PORT,
        callbackPath = MCP_OAUTH_CALLBACK_PATH,
    )
    private val oauthCoordinator = McpOAuthCoordinator(
        settingsStore = settingsStore,
        appScope = appScope,
        oauthClient = OAuthHttpClient(oauthPublicOkHttpClient),
        loopbackOAuthClient = OAuthHttpClient(oauthLoopbackOkHttpClient),
        discoveryClient = McpOAuthDiscoveryClient(
            httpClient = oauthPublicOkHttpClient,
            loopbackHttpClient = oauthLoopbackOkHttpClient,
        ),
        callbackServer = oauthCallbackServer,
        authorizationLauncher = CustomTabsOAuthAuthorizationLauncher,
        loopbackAuthorizationLauncher = OAuthAuthorizationLauncher { context, url ->
            CustomTabsOAuthAuthorizationLauncher.launch(context, url, allowLoopbackHttp = true)
        },
        updateStatus = statusStore::update,
    )
    private val sessionRegistry = McpSessionRegistry(
        settingsStore = settingsStore,
        appScope = appScope,
        httpClient = httpClient,
        oauthCoordinator = oauthCoordinator,
        statusStore = statusStore,
    )

    init {
        appScope.launch {
            settingsStore.settingsFlow
                .map { settings -> settings.mcpServers }
                .distinctUntilChanged()
                .collect(sessionRegistry::reconcile)
        }
    }

    val syncingStatus: StateFlow<Map<Uuid, McpStatus>>
        get() = statusStore.status

    fun getClient(config: McpServerConfig): Client? = sessionRegistry.getClient(config.id)

    fun getStatus(config: McpServerConfig): Flow<McpStatus> = sessionRegistry.getStatus(config.id)

    internal fun getActiveServerInstructions(
        assistant: Assistant,
        servers: List<McpServerConfig> = settingsStore.settingsFlow.value.mcpServers,
    ): List<Pair<String, String>> =
        collectMcpServerInstructions(servers, assistant.mcpServers, sessionRegistry::getServerInstructions)

    fun getAllAvailableTools(assistant: Assistant): List<Triple<Uuid, String, McpTool>> {
        val settings = settingsStore.settingsFlow.value
        return settings.mcpServers
            .filter { it.commonOptions.enable && it.id in assistant.mcpServers }
            .flatMap { server ->
                server.commonOptions.tools
                    .filter { tool -> tool.enable }
                    .map { tool -> Triple(server.id, server.commonOptions.name, tool) }
            }
    }

    fun getAvailableSkills(assistant: Assistant): List<McpSkillRef> =
        settingsStore.settingsFlow.value.mcpServers
            .filter { it.commonOptions.enable && it.id in assistant.mcpServers }
            .flatMap { it.availableSkills() }

    suspend fun readSkill(skill: McpSkillRef, path: String?): String =
        sessionRegistry.readSkill(skill.serverId, skill.uri, path)

    suspend fun callTool(serverId: Uuid, toolName: String, args: JsonObject): List<UIMessagePart> =
        executeMcpCall(::convertImageContentToFilePart) { sessionRegistry.callTool(serverId, toolName, args) }

    suspend fun addClient(config: McpServerConfig) = sessionRegistry.addClient(config)

    suspend fun removeClient(config: McpServerConfig) = sessionRegistry.removeClient(config)

    suspend fun syncAll() = sessionRegistry.syncAll()

    fun startAuthorization(config: McpServerConfig, context: Context) {
        oauthCoordinator.startAuthorization(config, context)
    }

    fun cancelAuthorization(config: McpServerConfig) {
        oauthCoordinator.cancelAuthorization(config.id)
    }

    /** 删除本机保存的授权信息并重新连接；放在 appScope 里，离开页面也能执行完。 */
    fun clearAuthorization(config: McpServerConfig) {
        appScope.launch {
            val freshConfig = oauthCoordinator.clearAuthorization(config)
            sessionRegistry.addClient(freshConfig)
        }
    }

    private suspend fun convertImageContentToFilePart(image: ImageContent): UIMessagePart.Image {
        val bytes = Base64.decode(image.data)
        val extension = android.webkit.MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(image.mimeType) ?: "bin"
        val entity = filesManager.saveUploadFromBytes(
            bytes = bytes,
            displayName = "mcp_image.$extension",
            mimeType = image.mimeType,
        )
        return UIMessagePart.Image(url = filesManager.getFile(entity).toUri().toString())
    }
}

internal suspend fun executeMcpCall(
    convertImage: suspend (ImageContent) -> UIMessagePart.Image,
    call: suspend () -> CallToolResult,
): List<UIMessagePart> {
    val result = try {
        call()
    } catch (e: CancellationException) {
        throw e
    } catch (_: McpClientUnavailableException) {
        return mcpError("mcp_unavailable", "MCP server unavailable. Reconnect it in MCP settings, then retry.")
    } catch (_: Exception) {
        return mcpError("mcp_call_failed", "MCP call failed. Check the connection and authorization before retrying.")
    }
    if (result.isError == true) {
        val details = result.structuredContent as? JsonObject
        val message = sequenceOf(details?.get("error"), details?.get("message"))
            .filterIsInstance<JsonPrimitive>().mapNotNull { it.contentOrNull }
            .plus(result.content.asSequence().filterIsInstance<TextContent>().map { it.text })
            .map { redactFreeTextSecrets(it.take(1024).trim().lineSequence().first()).take(512) }
            .firstOrNull { it.isNotBlank() }
        return mcpError("mcp_tool_error", message ?: "MCP tool failed. Check the arguments and server status.")
    }
    return result.content.map { content ->
        when (content) {
            is TextContent -> UIMessagePart.Text(content.text)
            is ImageContent -> convertImage(content)
            else -> UIMessagePart.Text(JsonInstant.encodeToString(content))
        }
    }
}

private fun mcpError(code: String, message: String) = listOf(
    UIMessagePart.Text(buildJsonObject {
        put("error", message)
        put("code", code)
    }.toString())
)
