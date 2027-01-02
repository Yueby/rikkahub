package me.rerere.rikkahub.enhancement.extensions

import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.enhancement.cards.CardDocumentBuilder
import me.rerere.rikkahub.enhancement.cards.areCardResourceAddressesAllowed
import me.rerere.rikkahub.enhancement.cards.isAllowedFakeIpTarget
import me.rerere.rikkahub.enhancement.cards.publicCardImageUrl
import me.rerere.rikkahub.enhancement.cards.resolveCardResourceRedirect
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage.Companion.encodeKv
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage.Companion.withoutPrototypeKeys
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

data class ExtensionCallResult(val ok: Boolean, val output: String?, val error: String?)

class ExtensionJsRuntime private constructor(
    private val storage: ExtensionStorage,
    private val allowFakeIp: () -> Boolean,
    private val isCurrent: (InstalledExtension) -> Boolean,
    private val httpTransport: ((Request, Boolean, Long) -> ExtensionHttpResponse)?,
) {
    constructor(
        storage: ExtensionStorage,
        allowFakeIp: () -> Boolean = { false },
        isCurrent: (InstalledExtension) -> Boolean = { true },
    ) : this(storage, allowFakeIp, isCurrent, null)

    internal constructor(
        storage: ExtensionStorage,
        allowFakeIp: () -> Boolean,
        httpTransport: (Request, Boolean, Long) -> ExtensionHttpResponse,
    ) : this(storage, allowFakeIp, { true }, httpTransport)

    suspend fun runRender(
        ext: InstalledExtension,
        text: String,
        depth: Int,
        role: String,
        conversationId: String? = null,
        assistantId: String? = null,
        streaming: Boolean = false,
        suppressLogs: Boolean = streaming,
    ): String =
        capture(ext, Invocation.RENDER, suppressLogs) {
            run(ext, Invocation.RENDER, conversationId, assistantId, buildJsonObject {
                put("text", text)
                put("depth", depth)
                put("role", role)
                put("streaming", streaming)
            }, suppressLogs = suppressLogs)
        }.output ?: text

    suspend fun runTool(
        ext: InstalledExtension,
        toolName: String,
        args: JsonObject,
        conversationId: String? = null,
        assistantId: String? = null,
    ): String =
        capture(ext, Invocation.TOOL) {
            require(ext.manifest.tools.any { it.name == toolName }) { "Unknown extension tool: $toolName" }
            run(ext, Invocation.TOOL, conversationId, assistantId, JsonPrimitive(toolName), args)
        }.output ?: """{"error":"Extension tool failed or returned no result"}"""

    suspend fun runPrompt(
        ext: InstalledExtension,
        assistantName: String,
        messageCount: Int,
        conversationId: String? = null,
        assistantId: String? = null,
    ): String? =
        capture(ext, Invocation.PROMPT) {
            run(ext, Invocation.PROMPT, conversationId, assistantId, buildJsonObject {
                put("assistantName", assistantName)
                put("messageCount", messageCount)
            })
        }.output

    suspend fun runAfterResponse(
        ext: InstalledExtension,
        text: String,
        assistantName: String,
        messageCount: Int,
        conversationId: String? = null,
        assistantId: String? = null,
    ) = runAfterResponse(ext, text, assistantName, messageCount, conversationId, assistantId, BackgroundHttpBudget())

    internal suspend fun runAfterResponse(
        ext: InstalledExtension,
        text: String,
        assistantName: String,
        messageCount: Int,
        conversationId: String?,
        assistantId: String?,
        budget: BackgroundHttpBudget,
    ) {
        capture(ext, Invocation.AFTER_RESPONSE) {
            run(ext, Invocation.AFTER_RESPONSE, conversationId, assistantId, buildJsonObject {
                put("text", text)
                put("assistantName", assistantName)
                put("messageCount", messageCount)
            }, backgroundBudget = budget)
        }
    }

    suspend fun runCardAction(
        ext: InstalledExtension,
        action: String,
        payload: JsonObject,
        conversationId: String? = null,
        assistantId: String? = null,
    ): ExtensionCallResult {
        require(extensionToolNamePattern.matches(action)) { "Invalid extension action" }
        return capture(ext, Invocation.CARD_ACTION) {
            run(ext, Invocation.CARD_ACTION, conversationId, assistantId, JsonPrimitive(action), payload)
        }
    }

    suspend fun runCommand(
        ext: InstalledExtension,
        commandName: String,
        args: String,
        conversationId: String? = null,
        assistantId: String? = null,
    ): ExtensionCallResult =
        capture(ext, Invocation.COMMAND) {
            require(ext.manifest.commands.any { it.name == commandName }) { "Unknown extension command: $commandName" }
            run(
                ext,
                Invocation.COMMAND,
                conversationId,
                assistantId,
                JsonPrimitive(commandName),
                JsonPrimitive(args),
                commandInput = args,
            )
        }

    suspend fun validateSyntax(source: String): String? =
        validateSyntax(InstalledExtension(ExtensionManifest("validate", "Validate"), false, source, 0))

    suspend fun validateSyntax(project: InstalledExtension): String? = try {
        val valid = withTimeoutOrNull(400) {
            fun checkGraph(snapshot: InstalledExtension) {
                quickJs(Dispatchers.Default, snapshot.moduleLoaderForProject()) {
                    memoryLimit = 8L * 1024 * 1024
                    maxStackSize = 512L * 1024
                    evaluationTimeoutMillis = 400
                    val esm = snapshot.manifest.moduleMode == ExtensionModuleMode.ESM
                    val file = PROJECT_ROOT + snapshot.manifest.entry
                    val code = compile(snapshot.scriptSource, filename = file, asModule = esm)
                    // Graph resolution checks imports without evaluation. Named exports are linked at invocation.
                    if (esm) resolveModuleGraph(code)
                }
            }
            checkGraph(project)
            for (lib in project.lockedLibraries.values) {
                checkGraph(InstalledExtension(lib.manifest, false, lib.source, 0, lib.files, lib.directories))
            }
            true
        }
        if (valid == true) null else "JavaScript syntax check timed out"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.conciseMessage()
    }

    private suspend fun run(
        ext: InstalledExtension,
        invocation: Invocation,
        conversationId: String?,
        assistantId: String?,
        vararg args: JsonElement,
        suppressLogs: Boolean = false,
        commandInput: String? = null,
        backgroundBudget: BackgroundHttpBudget? = null,
    ): String? {
        require(
            ext.enabled && ext.manifest.kind == ExtensionKind.SCRIPT &&
                invocation.capability in ext.manifest.capabilities
        ) { "Extension hook is unavailable" }
        val permissions = ext.manifest.permissions
        val canUseKv = permissions.kv
        val backgroundHttp = invocation == Invocation.AFTER_RESPONSE && permissions.allowBackgroundHttp
        val canUseHttp = (invocation.allowsHttp || backgroundHttp) && permissions.allowedDomains.isNotEmpty()
        val context = buildJsonObject {
            put("conversationId", conversationId?.let { JsonPrimitive(it) } ?: JsonNull)
            put("assistantId", assistantId?.let { JsonPrimitive(it) } ?: JsonNull)
        }
        return if ((canUseKv && invocation.writesKv) ||
            (conversationId != null && (commandInput != null || canUseHttp))) {
            val observed = linkedSetOf<String>()
            commandInput?.let { collectExtensionImageUrls(it, observed) }
            val writtenGlobalKeys = mutableSetOf<String>()
            storage.transactionWithSession(
                ext.manifest.id,
                conversationId,
                observed,
                writtenGlobalKeys,
                useKv = canUseKv,
            ) { snapshot, session ->
                check(isCurrent(ext)) { "Extension is no longer active" }
                val global = snapshot.takeIf { canUseKv }
                evaluate(
                    ext, invocation, context, global, session, args, global, session, suppressLogs,
                    canUseHttp, backgroundBudget, observed, writtenGlobalKeys,
                ).also { check(isCurrent(ext)) { "Extension is no longer active" } }
            }
        } else {
            val snapshot = if (canUseKv) storage.readSnapshot(ext.manifest.id) else null
            val session = if (canUseKv && conversationId != null) {
                storage.readSessionSnapshot(ext.manifest.id, conversationId)
            } else {
                null
            }
            check(isCurrent(ext)) { "Extension is no longer active" }
            evaluate(
                ext, invocation, context, snapshot, session, args, suppressLogs = suppressLogs,
                canUseHttp = canUseHttp, backgroundBudget = backgroundBudget,
            )
        }
    }

    private suspend fun evaluate(
        ext: InstalledExtension,
        invocation: Invocation,
        context: JsonObject,
        snapshot: Map<String, JsonElement>?,
        sessionSnapshot: Map<String, JsonElement>?,
        args: Array<out JsonElement>,
        writable: MutableMap<String, JsonElement>? = null,
        sessionWritable: MutableMap<String, JsonElement>? = null,
        suppressLogs: Boolean = false,
        canUseHttp: Boolean = false,
        backgroundBudget: BackgroundHttpBudget? = null,
        observedUrls: MutableSet<String>? = null,
        writtenGlobalKeys: MutableSet<String>? = null,
    ): String? = withContext(Dispatchers.Default) {
        val manifest = ext.manifest
        val esm = manifest.moduleMode == ExtensionModuleMode.ESM
        val metadata = buildJsonObject {
            put("id", manifest.id)
            put("name", manifest.name)
            put("version", manifest.version)
        }
        val timeoutMillis = if (canUseHttp && backgroundBudget != null) {
            maxOf(invocation.timeoutMillis, minOf(5000L, backgroundBudget.remainingMillis()))
        } else {
            invocation.timeoutMillis
        }
        val result = withTimeoutOrNull(timeoutMillis) {
            val hookDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            val deadline = if (canUseHttp && backgroundBudget != null) backgroundBudget.deadline else hookDeadline
            quickJs(Dispatchers.Default, ext.moduleLoaderForProject()) {
                memoryLimit = 8L * 1024 * 1024
                maxStackSize = 512L * 1024
                evaluationTimeoutMillis = timeoutMillis
                var logs = 0
                function("__extLog") { values ->
                    if (!suppressLogs && logs < 10) {
                        logs++
                        if (isCurrent(ext)) {
                            ExtensionLogStore.append(
                                manifest.id,
                                ExtensionLogLevel.INFO,
                                invocation.name.lowercase(),
                                (values[0] as String).take(300),
                            )
                        }
                    }
                    Unit
                }
                fun bindKv(
                    prefix: String,
                    valuesByKey: Map<String, JsonElement>?,
                    draft: MutableMap<String, JsonElement>?,
                    writtenKeys: MutableSet<String>? = null,
                ) {
                    if (valuesByKey != null) {
                        function("${prefix}Get") { values -> valuesByKey[values[0] as String]?.toString() }
                        function("${prefix}Keys") { Json.encodeToString(valuesByKey.keys) }
                    }
                    if (draft == null) return
                    function("${prefix}Set") { values ->
                        val key = values[0] as String
                        val encoded = values[1] as String
                        if (key !in ExtensionStorage.prototypeKeys) {
                            require(
                                key.length <= ExtensionStorage.MAX_KV_BYTES &&
                                    encoded.length <= ExtensionStorage.MAX_KV_BYTES
                            )
                            val value = Json.parseToJsonElement(encoded).withoutPrototypeKeys()
                            (draft + (key to value)).encodeKv()
                            draft[key] = value
                            writtenKeys?.add(key)
                        }
                        Unit
                    }
                    function("${prefix}Remove") { values ->
                        draft.remove(values[0] as String)
                        Unit
                    }
                }
                bindKv("__extKv", snapshot, writable, writtenGlobalKeys)
                bindKv("__extSessionKv", sessionSnapshot, sessionWritable)
                if (canUseHttp) {
                    function("__extHttp") { values ->
                        val useFakeIp = allowFakeIp()
                        requestExtensionHttp(
                            manifest.permissions,
                            values[0] as String,
                            values[1] as? String,
                            values[2] as? String,
                            useFakeIp,
                        ) { request ->
                            backgroundBudget?.claimRequest(manifest.id)
                            val transport = httpTransport
                            if (transport != null) {
                                transport(request, useFakeIp, deadline)
                            } else {
                                executeHttp(
                                    if (useFakeIp) fakeIpHttpClient else publicHttpClient,
                                    request,
                                    deadline
                                )
                            }
                        }.also { response ->
                            if (observedUrls != null) collectExtensionImageUrls(response, observedUrls)
                        }
                    }
                }
                val bootstrap = """
                    (() => {
                        const parse = JSON.parse, stringify = JSON.stringify, asString = String;
                        const ext = {
                            extension: Object.freeze(parse(${JsonPrimitive(metadata.toString())})),
                            context: Object.freeze(parse(${JsonPrimitive(context.toString())}))
                        };
                        const { __extHttp: http, __extLog: log } = globalThis;
                        delete globalThis.__extHttp;
                        delete globalThis.__extLog;
                        ext.log = msg => log(asString(msg).slice(0, 300));
                        for (const [name, prefix] of [['kv', '__extKv'], ['sessionKv', '__extSessionKv']]) {
                            const [get, keys, set, remove] = ['Get', 'Keys', 'Set', 'Remove'].map(suffix => {
                                const key = prefix + suffix;
                                const binding = globalThis[key];
                                delete globalThis[key];
                                return binding;
                            });
                            if (get) ext[name] = Object.freeze({
                                get: key => { const value = get(asString(key)); return value == null ? undefined : parse(value); },
                                keys: () => parse(keys()),
                                ...(set ? { set: (key, value) => set(asString(key), stringify(value)),
                                    remove: key => remove(asString(key)) } : {})
                            });
                        }
                        if (http) ext.http = Object.freeze({
                            get: (url, headers) => http(asString(url), null, headers == null ? null : stringify(headers)),
                            post: (url, body, headers) => http(asString(url),
                                typeof body === 'string' ? body : stringify(body ?? null),
                                headers == null ? null : stringify(headers))
                        });
                        Object.defineProperty(globalThis, 'RikkaExt', { value: Object.freeze(ext) });
                        return entry => {
                            if (typeof entry !== 'function') throw new Error('Missing hook: ${invocation.function}');
                            const value = entry(${args.joinToString { "parse(${JsonPrimitive(it.toString())})" }});
                            if (${invocation == Invocation.AFTER_RESPONSE}) return null;
                            if (value == null) return null;
                            const output = typeof value === 'object' ? stringify(value) : asString(value);
                            if (output != null && output.length > ${invocation.maxBytes}) throw new Error('Output too large');
                            return output ?? null;
                        };
                    })()
                """.trimIndent()
                val result = if (esm) {
                    // Static imports run before the module body. Remove host bindings in a separate script first.
                    evaluate<Unit>("const __invokeHook = $bootstrap", asModule = false)
                    evaluate<Unit>(
                        """
                        import { ${invocation.function} as hook } from ${JsonPrimitive("./" + manifest.entry)};
                        globalThis.__projectHook = hook;
                        """.trimIndent(),
                        filename = EXTENSION_RUNNER,
                        asModule = true,
                    )
                    evaluate<String?>("__invokeHook(globalThis.__projectHook)", asModule = false)
                } else {
                    val hook = invocation.function
                    val script = ext.scriptSource + "\n;typeof $hook === 'function' ? $hook : null;"
                    evaluate<String?>("$bootstrap((0, eval)(${JsonPrimitive(script)}))", asModule = false)
                }
                require(result == null || result.encodeToByteArray().size <= invocation.maxBytes)
                Completed(result)
            }
        } ?: error("Extension hook timed out")
        result.output
    }

    private fun executeHttp(client: OkHttpClient, request: Request, deadline: Long): ExtensionHttpResponse {
        val remaining = minOf(deadline - System.nanoTime(), TimeUnit.SECONDS.toNanos(5))
        require(remaining > 0) { "Extension deadline reached" }
        val call = client.newCall(request)
        val result = CompletableFuture<ExtensionHttpResponse>()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.completeExceptionally(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    result.complete(readExtensionHttpResponse(response))
                } catch (e: Exception) {
                    result.completeExceptionally(e)
                }
            }
        })
        return try {
            result.get(remaining, TimeUnit.NANOSECONDS)
        } finally {
            call.cancel()
        }
    }

    private suspend fun capture(
        ext: InstalledExtension,
        invocation: Invocation,
        suppressLogs: Boolean = false,
        block: suspend () -> String?,
    ): ExtensionCallResult = try {
        ExtensionCallResult(ok = true, output = block(), error = null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val message = e.conciseMessage()
        if (!suppressLogs && isCurrent(ext)) {
            ExtensionLogStore.append(ext.manifest.id, ExtensionLogLevel.ERROR, invocation.name.lowercase(), message)
        }
        ExtensionCallResult(ok = false, output = null, error = message)
    }

    private fun Exception.conciseMessage(): String =
        message?.lineSequence()?.firstOrNull()?.take(300)?.takeIf(String::isNotBlank) ?: javaClass.simpleName

    private data class Completed(val output: String?)

    private enum class Invocation(
        val capability: ExtensionCapability,
        val function: String,
        val timeoutMillis: Long,
        val maxBytes: Int,
        val writesKv: Boolean = false,
        val allowsHttp: Boolean = false,
    ) {
        RENDER(ExtensionCapability.RENDER, "renderMessage", 400, 128 * 1024),
        TOOL(ExtensionCapability.TOOLS, "runTool", 5000, 32 * 1024, writesKv = true, allowsHttp = true),
        PROMPT(ExtensionCapability.PROMPT, "buildPrompt", 500, 4 * 1024),
        AFTER_RESPONSE(ExtensionCapability.AFTER_RESPONSE, "onAfterResponse", 800, 32 * 1024, writesKv = true),
        CARD_ACTION(ExtensionCapability.CARD_ACTIONS, "onCardAction", 1000, 32 * 1024, writesKv = true),
        COMMAND(ExtensionCapability.COMMANDS, "runCommand", 5000, 32 * 1024, writesKv = true, allowsHttp = true),
    }

    private companion object {
        val publicHttpClient by lazy { httpClient(allowFakeIp = false) }
        val fakeIpHttpClient by lazy { httpClient(allowFakeIp = true) }

        fun httpClient(allowFakeIp: Boolean) = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(5, TimeUnit.SECONDS)
            .dns { host ->
                Dns.SYSTEM.lookup(host).also { addresses ->
                    if (!areCardResourceAddressesAllowed(addresses, allowFakeIp)) {
                        throw UnknownHostException("Extension HTTP requires a public IP address")
                    }
                }
            }
            .build()
    }
}

internal class BackgroundHttpBudget(
    private val maxRequestsPerExtension: Int = 2,
    private val durationNanos: Long = TimeUnit.SECONDS.toNanos(5),
    private val nanoTime: () -> Long = System::nanoTime,
) {
    val deadline: Long by lazy { nanoTime() + durationNanos }
    private val requestCounts = mutableMapOf<String, Int>()

    fun remainingMillis(): Long = TimeUnit.NANOSECONDS.toMillis((deadline - nanoTime()).coerceAtLeast(0))

    @Synchronized
    fun claimRequest(extensionId: String) {
        if (maxRequestsPerExtension <= 0 || deadline - nanoTime() <= 0) {
            throw IOException("Extension deadline reached")
        }
        val count = requestCounts.getOrDefault(extensionId, 0)
        if (count >= maxRequestsPerExtension) throw IOException("Background HTTP request limit reached")
        requestCounts[extensionId] = count + 1
    }

    companion object {
        fun exhausted(): BackgroundHttpBudget = BackgroundHttpBudget(
            maxRequestsPerExtension = 0,
            durationNanos = 0L,
        )
    }
}

private const val MAX_HTTP_BYTES = 256 * 1024
private const val MAX_HTTP_REDIRECTS = 3
private val extensionHttpRedirectCodes = setOf(301, 302, 303, 307, 308)
private val headerNamePattern = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}")
private val forbiddenHeaders = setOf(
    "host", "cookie", "connection", "content-length", "transfer-encoding", "upgrade", "te", "trailer", "keep-alive",
)
private val safeRedirectHeaders = setOf(
    "accept",
    "accept-language",
    "user-agent",
    "cache-control",
    "if-none-match",
    "if-modified-since",
)
private val observedUrlPattern = Regex("""https://[^\s<>"'\\]+""", RegexOption.IGNORE_CASE)

internal fun collectExtensionImageUrls(input: String, observed: MutableSet<String>) {
    for (match in observedUrlPattern.findAll(input.replace("\\/", "/"))) {
        val candidate = match.value.trimEnd(',', '}', ']', ')', '.')
        if (candidate.length > ExtensionStorage.MAX_AUTHORIZED_IMAGE_URL_LENGTH) continue
        val url = publicCardImageUrl(candidate)
            ?.takeIf { it.length <= ExtensionStorage.MAX_AUTHORIZED_IMAGE_URL_LENGTH } ?: continue
        observed.remove(url)
        observed.add(url)
    }
}

internal fun parseExtensionHttpHeaders(encoded: String?): Headers {
    if (encoded == null) return Headers.Builder().build()
    val objectValue = Json.parseToJsonElement(encoded) as? JsonObject ?: error("Expected HTTP headers object")
    require(objectValue.size <= 16) { "Too many HTTP headers" }
    return Headers.Builder().apply {
        for ((name, element) in objectValue) {
            require(headerNamePattern.matches(name)) { "Invalid HTTP header name" }
            val lower = name.lowercase()
            require(lower !in forbiddenHeaders && !lower.startsWith("proxy-") && !lower.startsWith("sec-")) {
                "HTTP header is not allowed"
            }
            require(element is JsonPrimitive && element.isString) { "Expected HTTP header string" }
            val value = element.content
            require(value.length <= 2048 && value.none { it == '\r' || it == '\n' || it == '\u0000' }) {
                "Invalid HTTP header value"
            }
            addUnsafeNonAscii(name, value)
        }
    }.build()
}

internal sealed interface ExtensionHttpResponse {
    data class Body(val text: String) : ExtensionHttpResponse
    data class Redirect(val location: String) : ExtensionHttpResponse
}

internal fun readExtensionHttpResponse(response: Response): ExtensionHttpResponse = response.use {
    if (it.request.method == "GET" && it.code in extensionHttpRedirectCodes) {
        ExtensionHttpResponse.Redirect(requireNotNull(it.header("Location")) { "Missing redirect location" })
    } else {
        check(it.isSuccessful) { "HTTP request failed" }
        ExtensionHttpResponse.Body(checkNotNull(it.body).byteStream().readBounded(MAX_HTTP_BYTES).decodeToString())
    }
}

internal fun requestExtensionHttp(
    permissions: ExtensionPermissions,
    url: String,
    body: String?,
    encodedHeaders: String?,
    allowFakeIp: Boolean,
    execute: (Request) -> ExtensionHttpResponse,
): String {
    require(CardDocumentBuilder.isAllowedExternalResourceUrl(url)) { "HTTPS public URL required" }
    var target = url.toHttpUrl()
    var headers = parseExtensionHttpHeaders(encodedHeaders)
    val postBody = body?.let {
        val bytes = it.encodeToByteArray()
        require(bytes.size <= MAX_HTTP_BYTES) { "HTTP request body is too large" }
        bytes.toRequestBody(if (headers["Content-Type"] ==
            null) {
            "application/json; charset=utf-8".toMediaType()
        } else {
            null
        })
    }
    val visited = mutableSetOf<String>()
    repeat(MAX_HTTP_REDIRECTS + 1) { hop ->
        val normalized = target.toString().substringBefore('#')
        require(CardDocumentBuilder.isAllowedExternalResourceUrl(normalized) &&
            target.isHttps && target.host in permissions.allowedDomains) { "Domain is not allowed" }
        require(!allowFakeIp || isAllowedFakeIpTarget(target)) { "Fake-IP target is not allowed" }
        require(visited.add(normalized)) { "HTTP redirect loop" }
        val request = Request.Builder().url(target).headers(headers).apply {
            if (postBody != null) post(postBody)
        }.build()
        when (val response = execute(request)) {
            is ExtensionHttpResponse.Body -> return response.text
            is ExtensionHttpResponse.Redirect -> {
                require(postBody == null && hop < MAX_HTTP_REDIRECTS) { "HTTP redirect is not allowed" }
                val next =
                    requireNotNull(target.resolveCardResourceRedirect(response.location)) { "Invalid HTTP redirect" }
                if (target.scheme != next.scheme || target.host != next.host || target.port != next.port) {
                    val unsafe = headers.names().filter { it.lowercase() !in safeRedirectHeaders }
                    headers = headers.newBuilder().apply { unsafe.forEach(::removeAll) }.build()
                }
                target = next
            }
        }
    }
    error("HTTP redirect limit reached")
}
