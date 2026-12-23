package me.rerere.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.ai.util.KeyRoulette
import okhttp3.Response
import java.io.IOException

// Match KeyRoulette's comma/whitespace splitting. A blank configuration still gets one
// attempt so that services that allow unauthenticated requests keep working.
private val apiKeySeparators = Regex("[\\s,]+")

internal suspend fun <T> executeWithApiKeyFailover(
    rawApiKeys: String,
    providerId: String,
    roulette: KeyRoulette = SearchService.keyRoulette,
    request: suspend (apiKey: String) -> T,
): Result<T> {
    val keys = rawApiKeys.split(apiKeySeparators).map(String::trim)
        .filter(String::isNotBlank).distinct().ifEmpty { listOf("") }
    val firstIndex = keys.indexOf(roulette.next(rawApiKeys, providerId)).coerceAtLeast(0)
    for (offset in keys.indices) {
        currentCoroutineContext().ensureActive()
        val key = keys[(firstIndex + offset) % keys.size]
        try {
            return Result.success(request(key))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SearchRequestFailure) {
            if (!e.canTryAnotherKey || key.isBlank() || offset == keys.lastIndex) {
                return Result.failure(e)
            }
        } catch (e: Exception) {
            val exposesKey = generateSequence<Throwable>(e) { cause ->
                cause.cause?.takeUnless { it === cause }
            }.any { cause ->
                keys.any { it.isNotBlank() && cause.message.orEmpty().contains(it) }
            }
            return Result.failure(if (exposesKey) IOException("Search request failed") else e)
        }
    }
    error("API key attempt list must not be empty")
}

internal class SearchRequestFailure(
    val canTryAnotherKey: Boolean,
    message: String,
) : IOException(message)

// Match provider error codes as well as natural-language descriptions, without using
// free-form response content in the returned exception.
private val credentialFailure = Regex(
    """\b(?:quota|credits?|balance|budget) (?:has been |is )?(?:exhausted|exceeded|depleted|insufficient)\b|""" +
        """\b(?:exceeded|exhausted|depleted) (?:your |the |current |monthly |daily )*(?:quota|credits?|balance|budget)\b|""" +
        """\b(?:insufficient|no more|no remaining|not enough|out of) (?:quota|credits?|balance|funds)\b|""" +
        """\b(?:billing (?:limit|disabled)|subscription (?:expired|inactive)|not have enough money)\b|""" +
        """\b(?:unauthori[sz]ed|authentication (?:failed|error|required)|invalid token)\b|""" +
        """\bapi keys? (?:is |are |has been )?(?:invalid|expired|revoked|disabled|plan inactive|lacks? access|does not have access)\b|""" +
        """\b(?:invalid|expired|revoked|disabled) api key\b|余额不足|额度不足|配额不足|密钥无效""",
    RegexOption.IGNORE_CASE,
)
private val rateLimitFailure = Regex(
    """\b(?:rate limit(?:ed|ing)?|usage limit|request limit|excessive requests|qps|qpm|qpd)\b|限流|请求频率""",
    RegexOption.IGNORE_CASE,
)
private val sharedRateLimit = Regex(
    """\b(?:global|server wide|service wide|network wide|network rate limit|""" +
        """per ip|this ip|client ip|ip based|ip address|""" +
        """ip (?:rate |usage |request )?limit|ip quota|(?:for|from|on) your ip)\b""",
    RegexOption.IGNORE_CASE,
)

internal fun searchStatusFailure(code: Int, detail: String = "", tavily: Boolean = false): SearchRequestFailure {
    val normalized = detail.replace(Regex("[_-]+"), " ")
    val canTryAnotherKey = when (code) {
        401, 402 -> true
        403, 429 -> !sharedRateLimit.containsMatchIn(normalized) &&
            (credentialFailure.containsMatchIn(normalized) || rateLimitFailure.containsMatchIn(normalized))
        432, 433 -> tavily
        else -> false
    }
    return SearchRequestFailure(canTryAnotherKey, "Search request failed (status $code)")
}

internal fun Response.requireSearchSuccess(tavily: Boolean = false): Response {
    if (isSuccessful) return this
    use {
        val detail = if (code == 403 || code == 429) peekBody(8192).string() else ""
        throw searchStatusFailure(code, detail, tavily)
    }
}
