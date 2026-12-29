package me.rerere.rikkahub.enhancement.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.focus.FocusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class CardWebViewKey(
    val card: CardKey,
    val allowExternalResources: Boolean,
    val interaction: Boolean,
    val communityCompat: Boolean,
    val conversationId: String?,
    val allowedImageUrls: Set<String> = emptySet(),
    val allowFakeIp: Boolean = false,
)

internal class CardWebView(
    context: Context,
    html: String,
    initialTheme: CardTheme,
    private val allowExternalResources: Boolean,
    private val focusManager: FocusManager,
    private val bridge: CardBridgeHandler? = null,
    private val enableCommunityCompat: Boolean = false,
    private val allowedImageUrls: Set<String> = emptySet(),
    private val allowFakeIp: Boolean = false,
) {
    val view = WebView(context)
    var onResize: ((Int) -> Unit)? = null
    var onCrash: (() -> Unit)? = null
    var onTouch: (() -> Unit)? = null
    var heightCapped = false
    var height = 0
        private set

    @Volatile
    private var destroyed = false

    @Volatile
    private var detached = false

    val isDestroyed: Boolean
        get() = destroyed

    @Volatile
    private var documentGeneration = 0L

    private val clickAuthorization = CardClickAuthorization(
        ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
    )
    private var zones = CardScrollZones()
    private var theme = initialTheme
    private var currentHtml = html
    private var ready = false

    val isReady: Boolean
        get() = ready
    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bridgeSlots = Semaphore(20)
    init {
        configure(allowExternalResources)
        loadHtml(html)
    }

    private fun loadHtml(html: String) {
        documentGeneration++
        clickAuthorization.cancel()
        zones = CardScrollZones()
        bridgeScope.coroutineContext.cancelChildren()
        ready = false
        currentHtml = html
        view.loadDataWithBaseURL(
            CardDocumentBuilder.ORIGIN,
            CardDocumentBuilder.build(
                html,
                theme,
                allowExternalResources,
                bridge != null,
                enableCommunityCompat,
                allowRemoteImages = allowedImageUrls.isNotEmpty(),
            ),
            "text/html",
            "UTF-8",
            null,
        )
    }

    fun updateHtml(newHtml: String) {
        if (destroyed || newHtml == currentHtml) return
        loadHtml(newHtml)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun configure(allowExternalResources: Boolean) {
        view.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            blockNetworkLoads = true
            mediaPlaybackRequiresUserGesture = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isAlgorithmicDarkeningAllowed = false
            }
        }
        view.setBackgroundColor(Color.TRANSPARENT)
        view.webChromeClient = WebChromeClient()
        view.addJavascriptInterface(RikkaCardHost(
            currentGeneration = { documentGeneration },
            onHeight = { gen, reported ->
                if (!destroyed && documentGeneration == gen && reported != height) {
                    height = reported
                    onResize?.invoke(reported)
                }
            },
            onZones = { gen, nextZones ->
                if (!destroyed && documentGeneration == gen) zones = nextZones
            },
            onInvoke = ::invokeBridge,
        ), "RikkaCardHost")
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (request.url.scheme == "data") return null
                if (destroyed || request.isForMainFrame || request.method != "GET") return blocked()
                val allowedImage = isAllowedCardImage(url, allowedImageUrls)
                if (allowExternalResources) {
                    if (!CardDocumentBuilder.isAllowedExternalResourceUrl(url)) return blocked()
                } else if (!allowedImage) {
                    return blocked()
                }
                val useFakeIp = allowFakeIp && allowedImage && request.requestHeaders.entries.none { (name, value) ->
                    name.equals("Sec-Fetch-Dest", ignoreCase = true) && !value.equals("image", ignoreCase = true)
                }
                val resource = staticResource(url, useFakeIp) ?: return blocked()
                if (!allowExternalResources && !resource.mimeType.orEmpty().startsWith("image/", ignoreCase = true)) {
                    resource.data?.close()
                    return blocked()
                }
                return resource
            }

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                view.evaluateJavascript(theme.updateScript(), null)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val callback = onCrash
                dispose()
                callback?.invoke()
                return true
            }
        }
        val touchDecider = CardTouchGestureDecider(
            touchSlopPx = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat(),
        )
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> clickAuthorization.down(event.rawX, event.rawY)
                MotionEvent.ACTION_MOVE -> clickAuthorization.move(event.rawX, event.rawY)
                MotionEvent.ACTION_UP -> clickAuthorization.up(event.rawX, event.rawY, SystemClock.uptimeMillis())
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> clickAuthorization.cancel()
            }
            val parent = view.parent
            val density = view.resources.displayMetrics.density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    onTouch?.invoke()
                    val x = event.x / density
                    val y = event.y / density
                    parent?.requestDisallowInterceptTouchEvent(
                        touchDecider.onDown(
                            xCss = x,
                            yCss = y,
                            rawX = event.rawX,
                            rawY = event.rawY,
                            heightCapped = heightCapped,
                            zones = zones,
                        ),
                    )
                }
                MotionEvent.ACTION_MOVE -> {
                    val x = event.x / density
                    val y = event.y / density
                    parent?.requestDisallowInterceptTouchEvent(
                        touchDecider.onMove(
                            xCss = x,
                            yCss = y,
                            rawX = event.rawX,
                            rawY = event.rawY,
                            heightCapped = heightCapped,
                            zones = zones,
                            canScrollHorizontally = view::canScrollHorizontally,
                            canScrollVertically = view::canScrollVertically,
                        ),
                    )
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touchDecider.reset()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
    }

    fun consumeRecentUserInteraction(windowMs: Long = 3_000L): Boolean =
        clickAuthorization.consume(SystemClock.uptimeMillis(), windowMs)

    fun applyTheme(newTheme: CardTheme) {
        if (destroyed || theme == newTheme) return
        theme = newTheme
        if (ready) view.evaluateJavascript(theme.updateScript(), null)
    }

    private fun invokeBridge(requestId: String, method: String, payloadJson: String): String? {
        val generation = documentGeneration
        val handler = bridge ?: return "Card interaction is unavailable"
        if (destroyed || detached) return "Card interaction is unavailable"
        if (!handler.tryAcquire()) return "Too many card requests"
        if (requestId.length !in 1..20 || requestId.any { it !in '0'..'9' } || method.length > 32) {
            return "Invalid card request"
        }
        if (payloadJson.length > MAX_RPC_PAYLOAD) return "Payload is too large"
        if (!bridgeSlots.tryAcquire()) return "Too many pending card requests"
        bridgeScope.launch {
            if (destroyed || detached || documentGeneration != generation) return@launch
            val result = handler.handle(method, payloadJson)
            if (destroyed || detached || documentGeneration != generation) return@launch
            val id = Json.encodeToString(requestId)
            val ok = Json.encodeToString(result.ok)
            val payload = Json.encodeToString(Json.encodeToString(result.payload))
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029")
            view.evaluateJavascript("window.__rikkaBridgeResolve?.($id, $ok, $payload)", null)
        }.invokeOnCompletion { bridgeSlots.release() }
        return null
    }

    fun pauseForDetach(expectedParent: ViewGroup? = null) {
        if (destroyed) return
        val currentParent = view.parent as? ViewGroup
        if (expectedParent != null && currentParent != null && currentParent !== expectedParent) return
        detached = true
        clickAuthorization.cancel()
        bridgeScope.coroutineContext.cancelChildren()
        removeFromParent()
        view.onPause()
    }

    fun removeFromParent() {
        val parent = view.parent as? ViewGroup ?: return
        // Reset and reparent can remove this child before Compose detaches its AndroidView holder.
        if (view.isAttachedToWindow && view.hasFocus()) {
            focusManager.clearFocus(force = true)
        }
        parent.removeView(view)
    }

    fun resumeForAttach() {
        if (destroyed) return
        detached = false
        view.onResume()
        view.requestLayout()
        view.invalidate()
        view.post {
            if (!destroyed && !detached) {
                view.onResume()
                view.requestLayout()
                view.invalidate()
            }
        }
    }

    fun dispose() {
        if (destroyed) return
        destroyed = true
        bridgeScope.cancel()
        view.stopLoading()
        removeFromParent()
        onResize = null
        onTouch = null
        onCrash = null
        view.destroy()
    }
}

private class RikkaCardHost(
    private val currentGeneration: () -> Long,
    private val onHeight: (Long, Int) -> Unit,
    private val onZones: (Long, CardScrollZones) -> Unit,
    private val onInvoke: (String, String, String) -> String?,
) {
    private val main = Handler(Looper.getMainLooper())
    private val reportedError = AtomicBoolean(false)

    @JavascriptInterface
    fun invoke(requestId: String?, method: String?, payloadJson: String?): String? {
        if (requestId == null || method == null || payloadJson == null) return "Invalid card request"
        return onInvoke(requestId, method, payloadJson)
    }

    @JavascriptInterface
    fun onResize(heightCssPx: Int) {
        val gen = currentGeneration()
        if (heightCssPx > 0) main.post { onHeight(gen, heightCssPx.coerceAtMost(100_000)) }
    }

    @JavascriptInterface
    fun onScrollZones(json: String) {
        val gen = currentGeneration()
        if (json.length > 16_384) return
        val zones = runCatching {
            val array = JSONArray(json)
            List(array.length().coerceAtMost(64)) { index ->
                val zone = array.getJSONArray(index)
                val top = zone.getDouble(1).toFloat()
                val bottom = zone.getDouble(3).toFloat()
                CardScrollZone(
                    left = zone.getDouble(0).toFloat(),
                    top = top,
                    right = zone.getDouble(2).toFloat(),
                    bottom = bottom,
                    canScrollUp = zone.getBoolean(4),
                    canScrollDown = zone.getBoolean(5),
                    canScrollLeft = zone.optBoolean(6, false),
                    canScrollRight = zone.optBoolean(7, false),
                    captureTouch = zone.optBoolean(8, false) && isCardTouchCaptureHeightAllowed(top, bottom),
                )
            }
        }.getOrNull() ?: return
        main.post { onZones(gen, CardScrollZones(zones)) }
    }

    @JavascriptInterface
    fun onError(message: String) {
        if (message.isNotBlank() && reportedError.compareAndSet(false, true)) {
            android.util.Log.d("RikkaCardHost", "Card script reported an error")
        }
    }
}

internal fun isCardTouchCaptureHeightAllowed(top: Float, bottom: Float): Boolean =
    bottom - top in 1f..96f

internal enum class CardTouchOwnership {
    UNDECIDED,
    CARD,
    PARENT,
}

/**
 * Decides touch ownership once per drag gesture before Compose's parent LazyColumn exceeds touch slop.
 *
 * Flipping `requestDisallowInterceptTouchEvent(true -> false)` mid-drag after the WebView has already
 * scrolled causes Compose's parent scrollable to suddenly consume the accumulated delta from ACTION_DOWN,
 * jumping the chat list. Locking ownership once decided eliminates that jump while still handing off
 * immediately on drags that start at an edge.
 */
internal class CardTouchGestureDecider(touchSlopPx: Float) {
    private val decisionSlopPx = (touchSlopPx * 0.45f).coerceAtLeast(1f)
    private var downRawX = 0f
    private var downRawY = 0f
    var ownership: CardTouchOwnership = CardTouchOwnership.UNDECIDED
        private set

    fun onDown(
        xCss: Float,
        yCss: Float,
        rawX: Float,
        rawY: Float,
        heightCapped: Boolean,
        zones: CardScrollZones,
    ): Boolean {
        downRawX = rawX
        downRawY = rawY
        ownership = when {
            zones.capturesTouchAt(xCss, yCss) -> CardTouchOwnership.CARD
            heightCapped || zones.hasAnyGestureAt(xCss, yCss) -> CardTouchOwnership.UNDECIDED
            else -> CardTouchOwnership.PARENT
        }
        return ownership != CardTouchOwnership.PARENT
    }

    fun onMove(
        xCss: Float,
        yCss: Float,
        rawX: Float,
        rawY: Float,
        heightCapped: Boolean,
        zones: CardScrollZones,
        canScrollHorizontally: (Int) -> Boolean,
        canScrollVertically: (Int) -> Boolean,
    ): Boolean {
        if (ownership == CardTouchOwnership.CARD) return true
        if (ownership == CardTouchOwnership.PARENT) return false
        val totalDx = rawX - downRawX
        val totalDy = rawY - downRawY
        if (maxOf(kotlin.math.abs(totalDx), kotlin.math.abs(totalDy)) < decisionSlopPx) {
            return true
        }
        val cardCanScroll = if (kotlin.math.abs(totalDx) > kotlin.math.abs(totalDy)) {
            val fingerRight = totalDx > 0f
            zones.canScrollHorizontalAt(xCss, yCss, fingerRight) ||
                canScrollHorizontally(if (fingerRight) -1 else 1)
        } else {
            val fingerDown = totalDy > 0f
            zones.canScrollAt(xCss, yCss, fingerDown) ||
                (heightCapped && canScrollVertically(if (fingerDown) -1 else 1))
        }
        ownership = if (cardCanScroll) CardTouchOwnership.CARD else CardTouchOwnership.PARENT
        return ownership == CardTouchOwnership.CARD
    }

    fun reset() {
        ownership = CardTouchOwnership.UNDECIDED
    }
}

private val staticClient by lazy { cardResourceClient(allowFakeIp = false) }
private val fakeIpImageClient by lazy { cardResourceClient(allowFakeIp = true) }

private fun cardResourceClient(allowFakeIp: Boolean): OkHttpClient =
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .dns { host ->
            Dns.SYSTEM.lookup(host).also { addresses ->
                if (!areCardResourceAddressesAllowed(addresses, allowFakeIp)) {
                    throw UnknownHostException("Non-public card resource address")
                }
            }
        }
        .addInterceptor { chain ->
            fetchCardStaticResource(chain.request().url, allowFakeIp, chain::proceed)
                ?: throw IOException("Blocked card resource")
        }
        .build()

private fun blocked() = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(byteArrayOf()),
)

private fun staticResource(url: String, allowFakeIp: Boolean): WebResourceResponse? = runCatching {
    val client = if (allowFakeIp) fakeIpImageClient else staticClient
    val response = client.newCall(Request.Builder().url(url).build()).execute()
    try {
        val body = response.body
        val type = body.contentType()
        val mime = type?.let { it.type + "/" + it.subtype }.orEmpty()
        val stream = object : FilterInputStream(body.byteStream()) {
            override fun close() = response.close()
        }
        WebResourceResponse(
            mime,
            type?.charset()?.name(),
            200,
            "OK",
            mapOf(
                "Access-Control-Allow-Origin" to CardDocumentBuilder.ORIGIN.removeSuffix("/"),
                "X-Content-Type-Options" to "nosniff"
            ),
            stream,
        )
    } catch (error: Throwable) {
        response.close()
        throw error
    }
}.getOrNull()
