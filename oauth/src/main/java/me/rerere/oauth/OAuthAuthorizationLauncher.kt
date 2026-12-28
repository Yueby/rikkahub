package me.rerere.oauth

import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.util.Locale

fun interface OAuthAuthorizationLauncher {
    fun launch(context: Context, authorizationUrl: String)
}

/** 使用 Custom Tabs 打开 OAuth 授权页面。 */
object CustomTabsOAuthAuthorizationLauncher : OAuthAuthorizationLauncher {
    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")

    override fun launch(context: Context, authorizationUrl: String) {
        launch(context, authorizationUrl, allowLoopbackHttp = false)
    }

    fun launch(
        context: Context,
        authorizationUrl: String,
        allowLoopbackHttp: Boolean,
    ) {
        validateLaunchUrl(authorizationUrl, allowLoopbackHttp = allowLoopbackHttp)
        val intent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        intent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.launchUrl(context, authorizationUrl.toUri())
    }

    internal fun validateLaunchUrl(
        authorizationUrl: String,
        allowLoopbackHttp: Boolean = false,
    ) {
        val url = authorizationUrl.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("非法的授权地址: $authorizationUrl")
        val rawUserInfo = runCatching { URI(authorizationUrl).rawUserInfo }.getOrNull()
        require(rawUserInfo == null && url.username.isEmpty() && url.password.isEmpty()) {
            "授权地址不能包含用户信息: $authorizationUrl"
        }
        val allowedScheme = url.scheme == "https" ||
            (allowLoopbackHttp && url.scheme == "http" && url.host.lowercase(Locale.ROOT) in LOOPBACK_HOSTS)
        require(allowedScheme) {
            "授权地址必须使用 HTTPS: $authorizationUrl"
        }
    }
}
