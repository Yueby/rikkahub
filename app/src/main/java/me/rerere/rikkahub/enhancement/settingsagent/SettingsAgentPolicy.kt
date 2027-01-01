package me.rerere.rikkahub.enhancement.settingsagent

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

private val settingsAgentWriteTools = setOf(
    SettingsAgentToolNames.SETTINGS_PATCH,
    SettingsAgentToolNames.SETTINGS_EDIT,
    SettingsAgentToolNames.SETTINGS_ROLLBACK,
    SettingsAgentToolNames.ASSISTANT_DELETE,
    SettingsAgentToolNames.AUTOMATION_UPSERT,
    SettingsAgentToolNames.AUTOMATION_TOGGLE,
    SettingsAgentToolNames.AUTOMATION_DELETE,
    SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY,
    SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY,
    SettingsAgentToolNames.EXTENSION_UPSERT,
    SettingsAgentToolNames.EXTENSION_BIND,
    SettingsAgentToolNames.EXTENSION_EDIT,
    SettingsAgentToolNames.EXTENSION_FILES,
    SettingsAgentToolNames.EXTENSION_DELETE,
    SettingsAgentToolNames.SKILL_WRITE,
    SettingsAgentToolNames.SKILL_EDIT,
    SettingsAgentToolNames.SKILL_DELETE,
)

internal fun settingsAgentToolNeedsApproval(name: String): Boolean = name in settingsAgentWriteTools

class SettingsAgentPolicyStore private constructor(
    private val state: MutableStateFlow<Boolean>,
    private val persist: (Boolean) -> Unit,
    private val fullAccess: () -> Boolean = { false },
) {
    constructor(initialValue: Boolean = false, persist: (Boolean) -> Unit = {}) :
        this(MutableStateFlow(initialValue), persist)

    private constructor(prefs: SharedPreferences) : this(prefs.getBoolean(KEY, false), {
        prefs.edit().putBoolean(KEY, it).apply()
    })

    private constructor(store: SettingsAgentPolicyStore) : this(store.state, store.persist)

    constructor(context: Context) : this(forContext(context))

    val allowSensitiveWritesFlow = state.asStateFlow()

    fun isAllowSensitiveWrites(): Boolean = state.value || fullAccess()

    // Only the tools of this assistant inherit full access. Never persist it as a global grant.
    internal fun forAssistant(hasFullAccess: () -> Boolean) =
        SettingsAgentPolicyStore(state, persist, hasFullAccess)

    fun setAllowSensitiveWrites(value: Boolean) = synchronized(state) {
        persist(value)
        state.value = value
    }

    companion object {
        private const val KEY = "allowSensitiveWrites"
        private val stores = ConcurrentHashMap<Context, SettingsAgentPolicyStore>()

        private fun preferences(context: Context) =
            context.applicationContext.getSharedPreferences("settings_agent_prefs", Context.MODE_PRIVATE)

        fun forContext(context: Context): SettingsAgentPolicyStore =
            stores.computeIfAbsent(context.applicationContext) { SettingsAgentPolicyStore(preferences(it)) }
    }
}

private val marker = JsonPrimitive("__REDACTED__")
private val blank = JsonPrimitive("")
private val sensitiveKeys = setOf(
    "apikey", "xapikey", "secret", "secrets", "secretkey", "accesskey", "accesskeyid",
    "secretaccesskey", "password", "passwd", "proxypassword", "webserveraccesspassword",
    "token", "accesstoken", "refreshtoken", "oauthtoken", "bearertoken", "idtoken",
    "sessiontoken", "authtoken", "privatekey", "clientsecret", "cookie", "authorization",
    "credential", "credentials", "chatgptregistrations", "registration",
)
private val sensitiveSections = setOf(
    "providers", "chatgptregistrations", "networksetting", "webdavconfig", "s3config", "uploads3config", "mcpservers",
    "searchservices", "searchcommonoptions", "searchserviceselected", "ttsproviders",
    "asrproviders", "selectedttsproviderid", "selectedasrproviderid", "mediagenerationproviders",
    "webserverenabled", "webserverport", "webserverjwtenabled", "webserveraccesspassword",
    "webserverlocalhostonly", "allowhtmlcardexternalresources", "allowhtmlcardfakeip",
)
private val publicHeaders = setOf(
    "accept", "accept-language", "content-type", "user-agent", "origin", "referer", "http-referer",
    "x-title", "anthropic-version", "anthropic-beta", "openai-beta", "x-goog-api-client",
)
private val credentialKeywords = listOf("auth", "key", "token", "cookie", "secret", "password", "passwd")

private fun normalizeKey(key: String): String =
    key.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

internal fun isSensitiveKey(key: String): Boolean = normalizeKey(key) in sensitiveKeys
internal fun isHeaders(key: String) = key.equals("headers", true) || key.equals("customHeaders", true)
internal fun isSensitiveHeader(name: String) = name.trim().lowercase() !in publicHeaders
internal fun isCredentialName(name: String) = isSensitiveKey(name) || credentialKeywords.any { name.contains(it, true) }

internal fun nativeFontPathChanged(before: JsonObject, after: JsonObject): Boolean {
    val key = "chatCustomFontPath"
    fun displayFontPath(settings: JsonObject) =
        (settings["displaySetting"] as? JsonObject)?.get(key) ?: blank
    return before[key] != after[key] || displayFontPath(before) != displayFontPath(after)
}
internal fun isUrlKey(key: String) = listOf("url", "uri", "endpoint", "path").any { key.contains(it, true) }

private val urlPattern = Regex("""^([a-z][a-z0-9+.-]*://)([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$""", RegexOption.IGNORE_CASE)
private val urlSchemes = setOf("http", "https", "ws", "wss", "socks", "socks5")
private val querySecrets = listOf("key", "token", "auth", "secret", "password", "passwd", "sig", "cookie", "credential")
private val redaction = marker.content

private data class CredentialUrl(
    val scheme: String,
    val authority: String,
    val path: String,
    val query: String,
    val fragment: String,
) {
    val userInfo = authority.substringBeforeLast('@', "")
    val host = authority.substringAfterLast('@')
    val parameters = query.removePrefix("?").split('&')

    fun sameLocation(other: CredentialUrl) =
        scheme.equals(other.scheme, true) && host.equals(other.host, true) && path == other.path

    private fun isSecret(parameter: String): Boolean {
        if ('=' !in parameter) return false
        val raw = parameter.substringBefore('=')
        val name = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return querySecrets.any { name.contains(it, true) }
    }

    fun mapSecrets(transform: (String, String, Int) -> String): String = buildString {
        append(scheme)
        if ('@' in authority) append(transform("", userInfo, 0)).append('@')
        append(host).append(path)
        if (query.isNotEmpty()) {
            append('?')
            val occurrences = mutableMapOf<String, Int>()
            append(parameters.joinToString("&") { parameter ->
                if (!isSecret(parameter)) return@joinToString parameter
                val name = parameter.substringBefore('=')
                val index = occurrences.getOrDefault(name, 0)
                occurrences[name] = index + 1
                name + "=" + transform(name, parameter.substringAfter('='), index)
            })
        }
        append(fragment)
    }

    fun credentials(): Map<Pair<String, Int>, String> = buildMap {
        mapSecrets { name, value, index ->
            put(name to index, value)
            value
        }
    }
}

private fun JsonElement.credentialUrl(key: String): CredentialUrl? {
    val text = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    val match = urlPattern.matchEntire(text)
    if (match != null) {
        val (scheme, authority, path, query, fragment) = match.destructured
        if (!isUrlKey(key) && scheme.substringBefore(':').lowercase() !in urlSchemes) return null
        return CredentialUrl(scheme, authority, path, query, fragment)
    }
    if ('?' !in text) return null
    val looksLikeUrlOrPath = isUrlKey(key) || text.startsWith("/") || text.startsWith("{{")
    if (!looksLikeUrlOrPath) return null
    val path = text.substringBefore('?')
    val rest = text.substringAfter('?')
    val query = "?" + rest.substringBefore('#')
    val fragment = if ('#' in rest) "#" + rest.substringAfter('#') else ""
    val candidate = CredentialUrl("", "", path, query, fragment)
    return candidate.takeIf { it.credentials().isNotEmpty() }
}

private fun JsonObject.primitive(key: String) =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.namedValue(container: String): Pair<String, String>? = when {
    isHeaders(container) -> primitive("first")?.let { "second" to it }
        ?: primitive("name")?.let { "value" to it }
    container == "customBodies" -> primitive("key")?.let { "value" to it }
    else -> null
}

private fun JsonElement.hasSecret() = this != JsonNull && (this !is JsonPrimitive || content.isNotBlank())

private fun JsonObject.isQuotaBody(key: String, container: String): Boolean =
    key == "body" && (container == "quotaQuery" || ("url" in this && "method" in this))

private fun JsonElement?.structuredBody(): JsonElement? {
    val text = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return runCatching { Json.parseToJsonElement(text) }.getOrNull()
        ?.takeIf { it is JsonObject || it is JsonArray }
}

internal fun isSensitiveHeaderValue(parent: JsonObject?, key: String, container: String, arrayContainer: String): Boolean =
    parent != null && (
        (isHeaders(container) && parent.secretField(key, container)) ||
            ((isHeaders(arrayContainer) || arrayContainer == "customBodies") &&
                parent.namedValue(arrayContainer)?.first == key &&
                parent.secretField(key, arrayContainer))
    )

private fun JsonObject.secretField(key: String, container: String): Boolean {
    val named = namedValue(container)
    return isSensitiveKey(key) ||
        (isHeaders(container) && named == null && isSensitiveHeader(key)) ||
        (key == named?.first && if (isHeaders(container)) {
            isSensitiveHeader(named.second)
        } else {
            isCredentialName(named.second) || get(key)?.let { containsSensitiveFields(it, key) } == true
        })
}

fun redactJson(element: JsonElement): JsonElement = redact(element, "")

private val freeTextUrl = Regex(
    """(?:\b[a-z][a-z0-9+.-]*://|(?<![^\s"'`(\[{:=])(?:/|\{\{))[^\s<>"'`)\]]+""",
    RegexOption.IGNORE_CASE,
)
private val freeTextQuerySecret = Regex(
    """([?&][^=&#\s<>"'`)\]]*(?:${querySecrets.joinToString("|")})[^=&#\s<>"'`)\]]*=)""" +
        """(\[REDACTED\]|[^&#\s<>"'`)\]]+)""",
    RegexOption.IGNORE_CASE,
)
private val freeTextAuthScheme = Regex(
    """(\b(?i:Bearer)[ \t]+)[^\s"',;<>`)\]]+|""" +
        """(\b(?i:Digest)[ \t]+)(?:[A-Za-z0-9_-]+[ \t]*=[ \t]*(?:\\?"(?:\\.|[^"\\\r\n])*\\?"|'[^'\r\n]*'|[^\s,"'<>`)\]\r\n]+)(?:[ \t]*,[ \t]*)*)+|""" +
        """(\b(?i:Basic)[ \t]+)(?:[A-Za-z0-9._-]+:[^\s"',;<>`)\]]+|(?=[A-Za-z0-9+/=_-]*[0-9=+/:-]|(?=[A-Za-z]*[a-z])[A-Za-z]+[A-Z])[A-Za-z0-9+/=_-]{4,})""",
)
private val freeTextKnownToken = Regex(
    """\b(?:sk-[A-Za-z0-9_-]{6,}|ghp_[A-Za-z0-9]{6,}|AIza[A-Za-z0-9_-]{6,}|xox[baprs]-[A-Za-z0-9-]{6,})"""
)
private val freeTextSecretKeys = (sensitiveKeys + setOf("proxyauthorization", "setcookie"))
    .sortedByDescending { it.length }
    .joinToString("|") { it.toList().joinToString("[-_]?") }
private val freeTextAssignment = Regex(
    """(?<![\w?&-])(["'`]?(?:[a-z0-9_-]+[-_])?(?:$freeTextSecretKeys)\b["'`]?[ \t]*[=:][ \t]*)[^\r\n]+""",
    RegexOption.IGNORE_CASE,
)

internal fun redactFreeTextSecrets(text: String): String {
    val replacement = "[REDACTED]"
    val urlsRedacted = freeTextUrl.replace(text) { match ->
        JsonPrimitive(match.value).credentialUrl("url")
            ?.mapSecrets { _, value, _ -> if (value.isEmpty()) value else replacement }
            ?: match.value
    }
    val queryRedacted = freeTextQuerySecret.replace(urlsRedacted) { "${it.groupValues[1]}$replacement" }
    val authRedacted = freeTextAuthScheme.replace(queryRedacted) { match ->
        val prefix = match.groupValues[1].ifEmpty { match.groupValues[2] }.ifEmpty { match.groupValues[3] }
        "$prefix$replacement"
    }
    val tokensRedacted = freeTextKnownToken.replace(authRedacted, replacement)
    return freeTextAssignment.replace(tokensRedacted) { "${it.groupValues[1]}$replacement" }
}

internal fun redactUrlPreview(value: JsonElement, key: String): JsonElement? =
    value.credentialUrl(key)?.let { redact(value, key) }
        ?: (value as? JsonPrimitive)?.takeIf { it.isString && (it.content.startsWith("/") || it.content.startsWith("{{")) }

private fun redact(element: JsonElement, container: String): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.mapValues { (key, value) ->
        if (element.secretField(key, container)) {
            if (value.hasSecret()) marker else blank
        } else if (element.isQuotaBody(key, container) && value is JsonPrimitive && value.isString && value.hasSecret()) {
            value.structuredBody()?.let { JsonPrimitive(redact(it, "").toString()) } ?: marker
        } else {
            redact(value, key)
        }
    })
    is JsonArray -> JsonArray(element.map { redact(it, container) })
    else -> element.credentialUrl(container)?.let { url ->
        JsonPrimitive(url.mapSecrets { _, value, _ -> if (value.isEmpty()) value else redaction })
    } ?: element
}

fun restoreRedactedSecrets(original: JsonElement, patched: JsonElement): JsonElement =
    restore(original, patched, "")

private fun restore(original: JsonElement?, patched: JsonElement, container: String): JsonElement =
    when (patched) {
        is JsonObject -> {
            val previous = original as? JsonObject
            val fields = patched.toMutableMap()
            previous?.forEach { (key, old) ->
                if (key !in fields && old.hasSecret()) {
                    val named = previous.namedValue(container)
                    val sameName = named == null || named == patched.namedValue(container)
                    if ((sameName && previous.secretField(key, container)) ||
                        (previous.isQuotaBody(key, container) && containsSensitiveBody(old)) ||
                        containsSensitiveFields(old, key)
                    ) fields[key] = old
                }
            }
            JsonObject(fields.mapValues { (key, value) ->
                val old = previous?.get(key)
                if (value == marker && (patched.secretField(key, container) || previous?.secretField(key, container) == true)) {
                    requireNotNull(old?.takeIf {
                        previous.secretField(key, container) && previous.namedValue(container) == patched.namedValue(container)
                    }) { "A redacted placeholder requires an existing secret" }
                } else if (patched.isQuotaBody(key, container) || previous?.isQuotaBody(key, container) == true) {
                    when {
                        value == marker -> requireNotNull(old) { "A redacted placeholder requires an existing secret" }
                        value == old -> value
                        else -> value.structuredBody()?.let { body ->
                            val restored = restore(old.structuredBody(), body, "")
                            if (restored == body) value else JsonPrimitive(restored.toString())
                        } ?: value
                    }
                } else {
                    restore(old, value, key)
                }
            })
        }
        is JsonArray -> {
            val previous = original as? JsonArray
            val identified = previous.orEmpty().mapNotNull { item ->
                item.identity(container)?.let { it to item }
            }.groupBy({ it.first }, { it.second })
            val occurrences = mutableMapOf<String, Int>()
            JsonArray(patched.mapIndexed { index, item ->
                val identity = item.identity(container)
                val occurrence = identity?.let { occurrences.getOrDefault(it, 0).also { count -> occurrences[it] = count + 1 } }
                val old = if (identity != null && occurrence != null) {
                    identified[identity]?.getOrNull(occurrence)
                } else {
                    previous?.getOrNull(index)?.takeIf { it.identity(container) == null }
                }
                restore(old, item, container)
            })
        }
        else -> {
            val url = patched.credentialUrl(container)
            if (url == null || redaction !in (patched as JsonPrimitive).content) patched
            else {
                val old = original?.credentialUrl(container)?.takeIf(url::sameLocation)?.credentials().orEmpty()
                JsonPrimitive(url.mapSecrets { name, value, index ->
                    if (value != redaction) value else requireNotNull(old[name to index]) {
                        "A redacted URL placeholder requires a matching original URL"
                    }
                })
            }
        }
    }

private fun JsonElement.identity(container: String): String? =
    (this as? JsonObject)?.let { item ->
        item.primitive("id") ?: item.namedValue(container)?.second?.let {
            if (isHeaders(container)) it.lowercase() else it
        }
    }

private fun containsSensitiveBody(value: JsonElement): Boolean =
    value is JsonPrimitive && value.isString && value.hasSecret() &&
        (value.structuredBody()?.let { containsSensitiveFields(it, "") } ?: true)

private fun containsSensitiveFields(value: JsonElement, container: String): Boolean = when (value) {
    is JsonObject -> value.any { (key, child) ->
        value.secretField(key, container) || (value.isQuotaBody(key, container) && containsSensitiveBody(child)) ||
            containsSensitiveFields(child, key)
    }
    is JsonArray -> value.any { containsSensitiveFields(it, container) }
    else -> value.credentialUrl(container)?.credentials()?.isNotEmpty() == true
}

internal val cardNetworkSettings = setOf("allowHtmlCardExternalResources", "allowHtmlCardFakeIp")
private val assistantGrantFields = setOf("mcpServers", "workspaceId", "extraWorkspaceIds")
private val privilegedTools = setOf("app_settings", "phone_use")

internal fun isSensitiveSettingsPath(path: String): Boolean {
    val segments = runCatching { parseSettingsPath(path.trim()) }.getOrNull() ?: return true
    return segments.isEmpty() || containsSensitivePath(segments)
}

private fun containsSensitivePath(segments: List<PathSegment>): Boolean {
    val keys = segments.filterIsInstance<PathSegment.Key>().map { it.name }
    return keys.firstOrNull()?.lowercase() in sensitiveSections ||
        (keys.firstOrNull() == "displaySetting" && keys.getOrNull(1) in cardNetworkSettings) ||
        (keys.firstOrNull() == "assistants" && (segments.getOrNull(2) as? PathSegment.Key)?.name in assistantGrantFields) ||
        keys.any(::isSensitiveKey) ||
        keys.zipWithNext().any { (key, next) ->
            isHeaders(key) && next != "-" && next.toIntOrNull() == null && isSensitiveHeader(next)
        }
}

fun findBlockedSensitivePath(
    paths: List<String>,
    ops: List<SettingsPatchOperation>,
    allowSensitiveWrites: Boolean,
): String? {
    if (allowSensitiveWrites) return null
    return (paths + ops.map { it.path }).firstOrNull { containsSensitivePath(parseSettingsPath(it)) } ?: ops.firstOrNull { op ->
        val segments = parseSettingsPath(op.path)
        val keys = segments.filterIsInstance<PathSegment.Key>().map { it.name }
        val container = keys.lastOrNull { isHeaders(it) || it == "customBodies" } ?: keys.lastOrNull().orEmpty()
        val addsPrivilegedTool = op.op == "add" && keys.firstOrNull() == "assistants" &&
            segments.getOrNull(2) == PathSegment.Key("localTools") && segments.size == 4 &&
            (op.value as? JsonObject)?.primitive("type") in privilegedTools
        addsPrivilegedTool || op.value?.let {
            (keys.takeLast(2) == listOf("quotaQuery", "body") && containsSensitiveBody(it)) ||
                containsSensitiveFields(it, container)
        } == true
    }?.path
}

private fun JsonObject.assistantsById(): Map<String, List<JsonObject>> =
    (get("assistants") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().groupBy { it.primitive("id").orEmpty() }

private fun JsonObject.privilegedTools(): List<JsonElement> =
    (get("localTools") as? JsonArray).orEmpty().filter {
        (it as? JsonObject)?.primitive("type") in privilegedTools
    }

/** Compare effective settings, including mutations made through parent paths and restores. */
internal fun sensitiveSettingsChanged(before: JsonObject, after: JsonObject): String? {
    val oldDisplay = before["displaySetting"] as? JsonObject
    val newDisplay = after["displaySetting"] as? JsonObject
    for (key in cardNetworkSettings) {
        if (oldDisplay?.get(key) != newDisplay?.get(key)) return "/displaySetting/$key"
    }

    val oldAssistants = before.assistantsById()
    val newAssistants = after.assistantsById()
    for (id in oldAssistants.keys + newAssistants.keys) {
        val old = oldAssistants[id].orEmpty()
        val new = newAssistants[id].orEmpty()
        for (index in 0 until maxOf(old.size, new.size)) {
            val previous = old.getOrNull(index)
            val current = new.getOrNull(index)
            for (key in assistantGrantFields) {
                fun grant(assistant: JsonObject?) =
                    assistant?.get(key)?.takeUnless { it == JsonNull || it == JsonArray(emptyList()) }
                if (grant(previous) != grant(current)) return "/assistants/$key"
            }
            val existingTools = previous?.privilegedTools().orEmpty().toMutableList()
            if (current?.privilegedTools().orEmpty().any { !existingTools.remove(it) }) return "/assistants/localTools"
        }
    }
    return (before.keys + after.keys).firstOrNull { key ->
        val old = before[key] ?: JsonNull
        val new = after[key] ?: JsonNull
        if (key.lowercase() in sensitiveSections) old != new
        else sensitiveValues(old, key) != sensitiveValues(new, key)
    }?.let { "/$it" }
}

internal fun rejectHeaderSecretReclassification(before: JsonObject, after: JsonObject) {
    val secrets = namedValues(before, sensitive = true)
    if (secrets.isEmpty()) return
    val previouslyPublic = namedValues(before, sensitive = false)
    require(namedValues(after, sensitive = false).none { it in secrets && it !in previouslyPublic }) {
        "Changing a sensitive header or body name requires a new value"
    }
}

private fun namedValues(root: JsonElement, sensitive: Boolean): Set<JsonElement> = buildSet {
    fun visit(element: JsonElement, container: String) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) ->
                val named = element.namedValue(container)
                if (key == named?.first || (isHeaders(container) && named == null && value is JsonPrimitive)) {
                    if (element.secretField(key, container) == sensitive && value.hasSecret()) add(value)
                } else {
                    visit(value, key)
                }
            }
            is JsonArray -> element.forEach { visit(it, container) }
            else -> Unit
        }
    }
    visit(root, "")
}

private fun sensitiveValues(element: JsonElement, key: String): Map<List<String>, Any> = buildMap {
    fun visit(value: JsonElement, path: List<String>, container: String) {
        when (value) {
            is JsonObject -> value.forEach { (key, child) ->
                if (value.secretField(key, container)) put(path + key, child)
                else if (value.isQuotaBody(key, container) && containsSensitiveBody(child)) {
                    val body = child.structuredBody()
                    if (body == null) put(path + key, child) else visit(body, path + key, "")
                } else visit(child, path + key, key)
            }
            is JsonArray -> {
                val occurrences = mutableMapOf<String, Int>()
                value.forEachIndexed { index, item ->
                    val identity = item.identity(container)
                    val segment = if (identity == null) "index:$index" else {
                        val count = (occurrences[identity] ?: 0) + 1
                        occurrences[identity] = count
                        "id:$identity:$count"
                    }
                    visit(item, path + segment, container)
                }
            }
            else -> value.credentialUrl(container)?.let { url ->
                val credentials = url.credentials()
                if (credentials.isNotEmpty()) put(path, listOf(url.scheme, url.host, url.path, credentials))
            }
        }
    }
    visit(element, emptyList(), key)
}
