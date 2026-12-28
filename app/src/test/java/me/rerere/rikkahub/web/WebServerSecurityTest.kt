package me.rerere.rikkahub.web

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.OAuthCredential
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.QuotaQuery
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationCustomHeader
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpOAuthState
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.McpTool
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.NetworkSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.FolderDAO
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.ConversationSessionManager
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import sun.misc.Unsafe
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.lang.reflect.Proxy
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

class WebServerSecurityTest {
    companion object {
        init {
            // Avoid slf4j-android calling android.util.Log.isLoggable() in plain JVM unit tests
            System.setProperty("slf4j.provider", "org.slf4j.helpers.NOP_FallbackServiceProvider")
        }
    }

    @get:Rule
    val temp = TemporaryFolder()

    @get:Rule
    val timeout: Timeout = Timeout.seconds(30)

    @Test
    fun `default settings enforce localhost only and LAN binding requires JWT auth with non-empty password`() {
        val defaults = Settings()
        assertTrue(defaults.webServerLocalhostOnly)
        assertFalse(canAllowLanWebServer(defaults))
        assertFalse(canAllowLanWebServer(defaults.copy(webServerJwtEnabled = true, webServerAccessPassword = "")))
        assertFalse(canAllowLanWebServer(defaults.copy(webServerJwtEnabled = true, webServerAccessPassword = "   ")))
        assertFalse(canAllowLanWebServer(defaults.copy(webServerJwtEnabled = false, webServerAccessPassword = "pass")))
        assertTrue(
            canAllowLanWebServer(defaults.copy(webServerJwtEnabled = true, webServerAccessPassword = "strong-password"))
        )
    }

    @Test
    fun `redactedForWeb strips all sensitive credentials while preserving Web UI fields`() {
        val canaries = canarySecrets()
        val settings = buildCanarySettings(canaries)

        val redacted = settings.redactedForWeb()
        val json = JsonInstant.encodeToString(redacted)

        for ((label, secret) in canaries) {
            assertFalse("Expected $label ($secret) to be redacted from web settings JSON", json.contains(secret))
        }

        // Verify non-sensitive fields required by web-ui/app/types/settings.ts are preserved
        assertEquals("tester", redacted.displaySetting.userNickname)
        assertEquals(settings.assistants.map { it.name }, redacted.assistants.map { it.name })
        assertEquals(settings.assistantTags, redacted.assistantTags)
        assertEquals(settings.modeInjections, redacted.modeInjections)
        assertEquals(settings.lorebooks, redacted.lorebooks)
        assertEquals(settings.quickMessages, redacted.quickMessages)
        assertEquals(settings.webServerJwtEnabled, redacted.webServerJwtEnabled)
        assertEquals(
            listOf("gpt-4o"),
            redacted.providers.filterIsInstance<ProviderSetting.OpenAI>().single().models.map { it.modelId }
        )
        assertEquals(
            listOf("search_docs"),
            redacted.mcpServers.single().commonOptions.tools.map { it.name }
        )
        assertEquals(
            listOf(CustomHeader("X-Custom-Header", "keep-me"), CustomHeader("Authorization", "")),
            redacted.providers.filterIsInstance<ProviderSetting.OpenAI>().single().customHeaders
        )
    }

    @Test
    fun `live server blocks untrusted CORS origins, redacts SSE settings, and enforces runtime JWT toggles`() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                File(temp.root, "web_security_settings.preferences_pb")
            }
            val settingsStore = SettingsStore(dataStore, scope)
            val canaries = canarySecrets()
            val canarySettings = buildCanarySettings(canaries).copy(
                webServerJwtEnabled = false,
                webServerAccessPassword = canaries.getValue("webServerAccessPassword"),
                webServerLocalhostOnly = true,
            )
            settingsStore.update { canarySettings }

            val port = findFreePort()
            val server = startWebServer(port = port, host = "127.0.0.1") {
                configureWebApi(
                    context = createStubContext(),
                    chatService = createStubChatService(),
                    conversationRepo = createStubConversationRepo(),
                    folderRepo = createStubFolderRepo(),
                    settingsStore = settingsStore,
                    filesManager = allocateInstance(),
                )
            }.start(wait = false)

            try {
                // Probe 1a: Untrusted Origin on GET /api/events must not receive wildcard or reflected ACAO
                val crossOriginReq = Request.Builder()
                    .url("http://127.0.0.1:$port/api/events")
                    .header("Origin", "https://example.invalid")
                    .get()
                    .build()
                httpClient.newCall(crossOriginReq).execute().use { resp ->
                    assertNull(
                        "Access-Control-Allow-Origin must be null for untrusted origin",
                        resp.header("Access-Control-Allow-Origin")
                    )
                    assertTrue(
                        "Cross-origin request to /api/events should be rejected (401/403), got ${resp.code}",
                        resp.code == 401 || resp.code == 403
                    )
                }

                // Probe 1b: Same-origin/local GET /api/events returns redacted event: settings payload
                val ssePayload = readFirstSseSettingsEvent(
                    url = "http://127.0.0.1:$port/api/events",
                    origin = "http://127.0.0.1:$port",
                )
                assertNotNull("Expected initial event: settings SSE data", ssePayload)
                for ((label, secret) in canaries) {
                    assertFalse(
                        "SSE settings event leaked $label",
                        ssePayload!!.contains(secret)
                    )
                }
                assertTrue(ssePayload!!.contains("tester"))

                // Probe 2: Enable JWT auth at runtime while server is running -> immediate 401/403
                settingsStore.update { it.copy(webServerJwtEnabled = true) }

                httpClient.newCall(
                    Request.Builder().url("http://127.0.0.1:$port/api/events").get().build()
                ).execute().use { resp ->
                    assertTrue(
                        "Unauthenticated /api/events must return 401 or 403 after runtime JWT enable, got ${resp.code}",
                        resp.code == 401 || resp.code == 403
                    )
                }

                httpClient.newCall(
                    Request.Builder()
                        .url("http://127.0.0.1:$port/api/settings/favorite-models")
                        .post("""{"modelIds":[]}""".toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { resp ->
                    assertTrue(
                        "Unauthenticated /api/* must return 401 or 403 after runtime JWT enable, got ${resp.code}",
                        resp.code == 401 || resp.code == 403
                    )
                }

                // Obtain a valid JWT token via /api/auth/token and verify authenticated SSE succeeds & stays redacted
                val token = fetchAuthToken(port, canaries.getValue("webServerAccessPassword"))
                val authedSsePayload = readFirstSseSettingsEvent(
                    url = "http://127.0.0.1:$port/api/events",
                    bearerToken = token,
                )
                assertNotNull("Expected authenticated event: settings SSE data", authedSsePayload)
                for ((label, secret) in canaries) {
                    assertFalse(
                        "Authenticated SSE settings event leaked $label",
                        authedSsePayload!!.contains(secret)
                    )
                }
            } finally {
                server.stop(200, 500)
                scope.coroutineContext.job.cancelAndJoin()
            }
        }

    @Test
    fun `non-loopback bind host enforces authentication even when webServerJwtEnabled is false`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(temp.root, "web_lan_security_settings.preferences_pb")
        }
        val settingsStore = SettingsStore(dataStore, scope)
        settingsStore.update {
            it.copy(
                webServerJwtEnabled = false,
                webServerAccessPassword = "lan-secret-password",
            )
        }

        val port = findFreePort()
        val server = startWebServer(port = port, host = "0.0.0.0") {
            configureWebApi(
                context = createStubContext(),
                chatService = createStubChatService(),
                conversationRepo = createStubConversationRepo(),
                folderRepo = createStubFolderRepo(),
                settingsStore = settingsStore,
                filesManager = allocateInstance(),
            )
        }.start(wait = false)

        try {
            httpClient.newCall(
                Request.Builder().url("http://127.0.0.1:$port/api/events").get().build()
            ).execute().use { resp ->
                assertTrue(
                    "Non-loopback server must require auth even if webServerJwtEnabled=false, got ${resp.code}",
                    resp.code == 401 || resp.code == 403
                )
            }
        } finally {
            server.stop(200, 500)
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun canarySecrets(): Map<String, String> = mapOf(
        "openaiApiKey" to "CANARY_OPENAI_KEY_111",
        "providerAuthHeader" to "CANARY_PROVIDER_AUTH_HEADER_222",
        "googlePrivateKey" to "CANARY_GOOGLE_PRIVATE_KEY_333",
        "chatgptToken" to "CANARY_CHATGPT_ACCESS_TOKEN_444",
        "chatgptRegistrationClient" to "CANARY_CHATGPT_CLIENT_555",
        "webDavPassword" to "CANARY_WEBDAV_PASSWORD_666",
        "s3SecretKey" to "CANARY_S3_SECRET_777",
        "uploadS3SecretKey" to "CANARY_UPLOAD_S3_SECRET_888",
        "proxyPassword" to "CANARY_PROXY_PASSWORD_999",
        "mcpHeaderToken" to "CANARY_MCP_HEADER_1010",
        "mcpOAuthToken" to "CANARY_MCP_OAUTH_1111",
        "mediaGenApiKey" to "CANARY_MEDIAGEN_KEY_1212",
        "ttsApiKey" to "CANARY_TTS_KEY_1313",
        "asrApiKey" to "CANARY_ASR_KEY_1414",
        "searchApiKey" to "CANARY_SEARCH_KEY_1515",
        "searxngPassword" to "CANARY_SEARXNG_PASS_1616",
        "webServerAccessPassword" to "CANARY_WEBSERVER_PASS_1717",
    )

    private fun buildCanarySettings(canaries: Map<String, String>): Settings {
        val assistantId = Uuid.random()
        return Settings(
            displaySetting = DisplaySetting(userNickname = "tester"),
            networkSetting = NetworkSetting(
                proxyUrl = "http://proxy.internal:8080",
                proxyUsername = "proxy-user",
                proxyPassword = canaries.getValue("proxyPassword"),
            ),
            assistantId = assistantId,
            assistants = listOf(
                Assistant(
                    id = assistantId,
                    name = "Test Assistant",
                    customHeaders = listOf(
                        CustomHeader("Authorization", "Bearer ${canaries.getValue("providerAuthHeader")}")
                    ),
                )
            ),
            assistantTags = listOf(Tag(id = Uuid.random(), name = "work")),
            providers = listOf(
                ProviderSetting.OpenAI(
                    name = "OpenAI",
                    apiKey = canaries.getValue("openaiApiKey"),
                    models = listOf(Model(modelId = "gpt-4o", displayName = "GPT-4o")),
                    customHeaders = listOf(
                        CustomHeader("X-Custom-Header", "keep-me"),
                        CustomHeader("Authorization", "Bearer ${canaries.getValue("providerAuthHeader")}"),
                    ),
                    quotaQuery = QuotaQuery(
                        enabled = true,
                        headers = listOf(CustomHeader("Authorization", "Bearer ${canaries.getValue("openaiApiKey")}")),
                    ),
                ),
                ProviderSetting.Google(
                    name = "Google",
                    apiKey = canaries.getValue("openaiApiKey"),
                    privateKey = canaries.getValue("googlePrivateKey"),
                    serviceAccountEmail = "svc@example.iam.gserviceaccount.com",
                ),
                ProviderSetting.ChatGPT(
                    name = "ChatGPT",
                    credential = OAuthCredential(accessToken = canaries.getValue("chatgptToken")),
                    registration = ChatGPTRegistration(clientId = canaries.getValue("chatgptRegistrationClient")),
                ),
            ),
            chatGPTRegistrations = listOf(
                ChatGPTRegistration(clientId = canaries.getValue("chatgptRegistrationClient"))
            ),
            webDavConfig = WebDavConfig(
                url = "https://dav.example.com",
                username = "davuser",
                password = canaries.getValue("webDavPassword"),
            ),
            s3Config = S3Config(
                endpoint = "https://s3.example.com",
                accessKeyId = "AKIA_CANARY",
                secretAccessKey = canaries.getValue("s3SecretKey"),
                bucket = "backup",
            ),
            uploadS3Config = S3Config(
                endpoint = "https://upload.s3.example.com",
                accessKeyId = "AKIA_UPLOAD",
                secretAccessKey = canaries.getValue("uploadS3SecretKey"),
                bucket = "uploads",
            ),
            mcpServers = listOf(
                McpServerConfig.SseTransportServer(
                    url = "https://mcp.example.com/sse",
                    commonOptions = McpCommonOptions(
                        enable = true,
                        name = "Docs MCP",
                        headers = listOf("Authorization" to "Bearer ${canaries.getValue("mcpHeaderToken")}"),
                        tools = listOf(McpTool(enable = true, name = "search_docs")),
                        oauth = McpOAuthState(
                            enabled = true,
                            clientSecret = canaries.getValue("mcpOAuthToken"),
                            accessToken = canaries.getValue("mcpOAuthToken"),
                            refreshToken = canaries.getValue("mcpOAuthToken"),
                        ),
                    ),
                )
            ),
            mediaGenerationProviders = listOf(
                MediaGenerationProviderSetting.OpenAI(
                    apiKey = canaries.getValue("mediaGenApiKey"),
                    customHeaders = listOf(
                        MediaGenerationCustomHeader("Authorization", "Bearer ${canaries.getValue("mediaGenApiKey")}")
                    ),
                )
            ),
            ttsProviders = listOf(
                TTSProviderSetting.OpenAI(apiKey = canaries.getValue("ttsApiKey"))
            ),
            asrProviders = listOf(
                ASRProviderSetting.OpenAIRealtime(apiKey = canaries.getValue("asrApiKey"))
            ),
            searchServices = listOf(
                SearchServiceOptions.TavilyOptions(apiKey = canaries.getValue("searchApiKey")),
                SearchServiceOptions.SearXNGOptions(
                    url = "https://searx.example.com",
                    username = "searx-user",
                    password = canaries.getValue("searxngPassword"),
                ),
            ),
            modeInjections = listOf(PromptInjection.ModeInjection(name = "Concise")),
            lorebooks = listOf(Lorebook(name = "World")),
            quickMessages = listOf(QuickMessage(title = "Hello", content = "Hi")),
            webServerJwtEnabled = true,
            webServerAccessPassword = canaries.getValue("webServerAccessPassword"),
        )
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private fun fetchAuthToken(port: Int, password: String): String {
        val req = Request.Builder()
            .url("http://127.0.0.1:$port/api/auth/token")
            .post("""{"password":"$password"}""".toRequestBody("application/json".toMediaType()))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            return Json.parseToJsonElement(body).jsonObject["token"]!!.jsonPrimitive.content
        }
    }

    private fun readFirstSseSettingsEvent(
        url: String,
        bearerToken: String? = null,
        origin: String? = null,
    ): String? {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
        if (bearerToken != null) {
            reqBuilder.header("Authorization", "Bearer $bearerToken")
        }
        if (origin != null) {
            reqBuilder.header("Origin", origin)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            assertEquals(200, resp.code)
            BufferedReader(InputStreamReader(resp.body.byteStream())).use { reader ->
                var currentEvent: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                        line.startsWith("data:") && currentEvent == "settings" -> {
                            return line.removePrefix("data:").trim()
                        }
                    }
                }
            }
            return null
        }
    }

    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

    private fun createStubContext(): ContextWrapper {
        val context: StubContext = allocateInstance()
        context.stubFilesDir = temp.root
        return context
    }

    private class StubContext : ContextWrapper(null) {
        lateinit var stubFilesDir: File

        override fun getFilesDir(): File = stubFilesDir
    }

    private fun createStubChatService(): ChatService {
        val sessionManager: ConversationSessionManager = allocateInstance()
        setField(sessionManager, "sessions", MutableStateFlow<Map<Uuid, Any>>(emptyMap()))
        val chatService: ChatService = allocateInstance()
        setField(chatService, "sessionManager", sessionManager)
        return chatService
    }

    private fun createStubConversationRepo(): ConversationRepository {
        val conversationDao = Proxy.newProxyInstance(
            ConversationDAO::class.java.classLoader,
            arrayOf(ConversationDAO::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getConversationsOfAssistant",
                "getInvalidationMetaOfAssistant",
                -> flowOf(emptyList<Any>())

                else -> null
            }
        } as ConversationDAO
        val repo: ConversationRepository = allocateInstance()
        setField(repo, "conversationDAO", conversationDao)
        return repo
    }

    private fun createStubFolderRepo(): FolderRepository {
        val folderDao = Proxy.newProxyInstance(
            FolderDAO::class.java.classLoader,
            arrayOf(FolderDAO::class.java),
        ) { _, method, _ ->
            if (method.name == "getFoldersOfAssistant") flowOf(emptyList<Any>()) else null
        } as FolderDAO
        val conversationDao = Proxy.newProxyInstance(
            ConversationDAO::class.java.classLoader,
            arrayOf(ConversationDAO::class.java),
        ) { _, _, _ -> null } as ConversationDAO
        return FolderRepository(folderDao, conversationDao)
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> allocateInstance(): T {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as Unsafe
        return unsafe.allocateInstance(T::class.java) as T
    }

    private fun setField(target: Any, fieldName: String, value: Any?) {
        val field = target.javaClass.getDeclaredField(fieldName)
        field.isAccessible = true
        field.set(target, value)
    }
}
