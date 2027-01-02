package me.rerere.rikkahub.phoneuse

internal const val SYSTEM_UI = "com.android.systemui"
private val lockedSimStates = setOf("PIN_REQUIRED", "PUK_REQUIRED", "NETWORK_LOCKED")
private val imeState = Regex("""\bmInputShown[ \t]*=[ \t]*(\S*)""")
private val dumpFailure = Regex(
    """failed to dump|timed out|\btimeout\b|unable to|remoteinputview|\bremote_input\b|exception\b|error dumping""" +
        """|dump failed|truncated|permission denial|can't dump|cannot dump|incomplete dump|\berror:""",
    RegexOption.IGNORE_CASE
)
private val focusLine = Regex("""(?m)^[ \t]*mCurrentFocus[ \t]*=[ \t]*([^\r\n]*)""")
private val window = Regex("""Window\{([a-fA-F0-9]+)\s+u\d+\s+([^}]+)\}""")
private val windowHeader = Regex("""Window #\d+ Window\{([a-fA-F0-9]+)\s+.*""")
private val ownerPackage = Regex("""\bpackage=([\w.]+)""")
private val challengeTitle = Regex("NotificationShade|Keyguard|Bouncer|StatusBar", RegexOption.IGNORE_CASE)
private val forbiddenTitle = Regex("SimPin|SimPuk|NetworkLocked|RemoteInput|EXITING", RegexOption.IGNORE_CASE)
private val bouncerState = Regex(
    """\b(?:mBouncerVisible|mBouncerShowing|mIsBouncerShowing|bouncerShowing|isPrimaryBouncerShowingOrWillBeShowing)\s*[:=]\s*(true|false)\b""",
    RegexOption.IGNORE_CASE
)

internal fun isSimLockedState(state: String): Boolean =
    state.split(',').any { it.trim().uppercase() in lockedSimStates }

internal fun isSystemUiBouncerExplicitlyHidden(dump: String): Boolean {
    if (dump.isBlank()) return false
    val states = bouncerState.findAll(dump).map { it.groupValues[1].lowercase() }.toList()
    return states.isNotEmpty() && states.all { it == "false" }
}

internal fun isImeDumpCleanAndClosed(dump: String): Boolean {
    if (dump.isBlank() || dumpFailure.containsMatchIn(dump)) return false
    val states = imeState.findAll(dump).map { it.groupValues[1] }.toList()
    return states.isNotEmpty() && states.all { it == "false" }
}

internal fun isSystemUiPinWindowFocus(displays: String, windows: String = displays): Boolean =
    systemUiPinWindowToken(displays, windows) != null

internal fun systemUiPinWindowToken(displays: String, windows: String = displays): String? {
    val focus = focusLine.findAll(displays).singleOrNull()?.groupValues?.get(1)?.trim() ?: return null
    val (token, title) = window.matchEntire(focus)?.destructured ?: return null
    if (!challengeTitle.containsMatchIn(title) || forbiddenTitle.containsMatchIn(title)) return null
    if ('/' in title && title.substringBefore('/') != SYSTEM_UI) return null

    // AOSP prints just "NotificationShade" in mCurrentFocus. Bind its token to the actual owner.
    var matchingWindow = false
    for (line in windows.lineSequence()) {
        val header = windowHeader.matchEntire(line.trimStart())
        if (header != null) {
            matchingWindow = header.groupValues[1] == token
        } else if (matchingWindow && "mOwnerUid=" in line) {
            return token.takeIf { ownerPackage.find(line)?.groupValues?.get(1) == SYSTEM_UI }
        }
    }
    return null
}

internal fun isSameSystemUiPinWindowFocused(displays: String, verifiedToken: String): Boolean {
    val focus = focusLine.findAll(displays).singleOrNull()?.groupValues?.get(1)?.trim() ?: return false
    val (token, title) = window.matchEntire(focus)?.destructured ?: return false
    if (token != verifiedToken) return false
    if (!challengeTitle.containsMatchIn(title) || forbiddenTitle.containsMatchIn(title)) return false
    return '/' !in title || title.substringBefore('/') == SYSTEM_UI
}

internal class PinCancellationTracker {
    private val cancelled = linkedSetOf<Long>()
    private var activeId: Long? = null
    private var activeThread: Thread? = null
    private var activeCancelled = false

    @Synchronized
    fun begin(requestId: Long): Boolean {
        if (activeId != null || isRequestCancelled(requestId)) return false
        activeId = requestId
        activeThread = Thread.currentThread()
        activeCancelled = false
        return true
    }

    @Synchronized
    fun cancel(requestId: Long) {
        if (activeId == requestId) {
            activeCancelled = true
            activeThread?.interrupt()
        }
        cancelled.add(requestId)
        if (cancelled.size > 64) cancelled.remove(cancelled.first())
    }

    @Synchronized
    fun isRequestCancelled(requestId: Long): Boolean =
        (activeId == requestId && activeCancelled) || requestId in cancelled

    @Synchronized
    fun finish(requestId: Long) {
        if (activeId != requestId) return
        // Don't leave the Binder pool thread interrupted for its next transaction.
        if (activeCancelled && activeThread === Thread.currentThread()) Thread.interrupted()
        activeId = null
        activeThread = null
    }
}
