package me.rerere.rikkahub.data.ai

import me.rerere.common.android.LogEntry
import me.rerere.common.android.Logging
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import java.util.Collections

internal val SENSITIVE_HTTP_HEADERS: Set<String> = Collections.unmodifiableSet(
    sortedSetOf(
        String.CASE_INSENSITIVE_ORDER,
        "Authorization",
        "Proxy-Authorization",
        "Cookie",
        "Set-Cookie",
        "x-api-key",
        "api-key",
        "x-goog-api-key",
    )
)

internal fun createHttpLoggingInterceptor(
    isDebug: Boolean,
    logger: HttpLoggingInterceptor.Logger = HttpLoggingInterceptor.Logger.DEFAULT,
): HttpLoggingInterceptor? {
    if (!isDebug) return null
    return HttpLoggingInterceptor(logger).apply {
        SENSITIVE_HTTP_HEADERS.forEach(::redactHeader)
        level = HttpLoggingInterceptor.Level.HEADERS
    }
}

internal fun OkHttpClient.withoutRequestLogging(): OkHttpClient = newBuilder().apply {
    interceptors().removeAll { it is RequestLoggingInterceptor || it is HttpLoggingInterceptor }
    networkInterceptors().removeAll { it is RequestLoggingInterceptor || it is HttpLoggingInterceptor }
}.build()

class RequestLoggingInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (!Logging.isRequestLoggingEnabled()) {
            return chain.proceed(chain.request())
        }

        val request = chain.request()
        val startTime = System.currentTimeMillis()

        val requestHeaders = request.headers.toMap()
        val requestBody = request.body?.let { body ->
            val buffer = Buffer()
            body.writeTo(buffer)
            buffer.readUtf8()
        }

        val response: Response
        var error: String? = null

        try {
            response = chain.proceed(request)
        } catch (e: Exception) {
            error = e.message
            Logging.logRequest(
                LogEntry.RequestLog(
                    tag = "HTTP",
                    url = request.url.toString(),
                    method = request.method,
                    requestHeaders = requestHeaders,
                    requestBody = requestBody,
                    error = error
                )
            )
            throw e
        }

        val durationMs = System.currentTimeMillis() - startTime
        val responseHeaders = response.headers.toMap()

        Logging.logRequest(
            LogEntry.RequestLog(
                tag = "HTTP",
                url = request.url.toString(),
                method = request.method,
                requestHeaders = requestHeaders,
                requestBody = requestBody,
                responseCode = response.code,
                responseHeaders = responseHeaders,
                durationMs = durationMs,
                error = error
            )
        )

        return response
    }

    private fun okhttp3.Headers.toMap(): Map<String, String> {
        return names().associateWith { name ->
            if (name in SENSITIVE_HTTP_HEADERS) {
                "██"
            } else {
                get(name) ?: ""
            }
        }
    }
}
