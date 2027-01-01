package me.rerere.rikkahub.phoneuse

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.IBinder
import android.os.PersistableBundle

internal const val CLIP_LABEL = "rikkahub_phoneuse_input"

internal fun sensitiveClip(label: String, text: String): ClipData = ClipData.newPlainText(label, text).apply {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
}

internal class ShellClipboard {
    private val type = Class.forName("android.content.IClipboard")
    private val binder = Class.forName("android.os.ServiceManager")
        .getMethod("getService", String::class.java).invoke(null, "clipboard")
    private val receiver = Class.forName("android.content.IClipboard\$Stub")
        .getMethod("asInterface", IBinder::class.java).invoke(null, binder)

    // The clipboard interface gained an attribution tag and then a virtual device ID.
    private val methods = listOf(
        arrayOf<Any?>("com.android.shell", null, 0, 0),
        arrayOf<Any?>("com.android.shell", null, 0),
        arrayOf<Any?>("com.android.shell", 0),
    ).firstNotNullOf { args ->
        val types = args.map { if (it is Int) Integer.TYPE else String::class.java }.toTypedArray()
        runCatching {
            Methods(
                args,
                type.getMethod("setPrimaryClip", ClipData::class.java, *types),
                type.getMethod("getPrimaryClipDescription", *types),
                type.getMethod("clearPrimaryClip", *types)
            )
        }.getOrNull()
    }

    private class Methods(
        val caller: Array<Any?>,
        val set: java.lang.reflect.Method,
        val description: java.lang.reflect.Method,
        val clear: java.lang.reflect.Method,
    )

    fun setText(label: String, text: String): Boolean {
        methods.set.invoke(receiver, sensitiveClip(label, text), *methods.caller)
        return matches(label)
    }

    fun clearIfMatches(label: String): Boolean {
        if (!matches(label)) return false
        methods.clear.invoke(receiver, *methods.caller)
        return true
    }

    private fun matches(label: String): Boolean =
        (methods.description.invoke(receiver, *methods.caller) as? ClipDescription)?.label?.toString() == label
}
