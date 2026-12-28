package me.rerere.oauth

import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

fun interface OAuthAuthorizationLauncher {
    fun launch(context: Context, authorizationUrl: String)
}

/** 使用 Custom Tabs 打开 OAuth 授权页面。 */
object CustomTabsOAuthAuthorizationLauncher : OAuthAuthorizationLauncher {
    override fun launch(context: Context, authorizationUrl: String) {
        validateLaunchUrl(authorizationUrl)
        val intent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        intent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.launchUrl(context, authorizationUrl.toUri())
    }

    internal fun validateLaunchUrl(authorizationUrl: String) {
        val url = authorizationUrl.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("非法的授权地址: $authorizationUrl")
        require(url.scheme == "https" && url.username.isEmpty() && url.password.isEmpty()) {
            "授权地址必须使用 HTTPS: $authorizationUrl"
        }
    }
}
