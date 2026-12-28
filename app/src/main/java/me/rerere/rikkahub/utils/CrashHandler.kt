package me.rerere.rikkahub.utils

import android.content.Context
import android.util.Log
import androidx.core.content.edit

private const val TAG = "CrashHandler"
private const val PREFS_NAME = "crash_handler"
private const val KEY_CRASHED = "crashed"
private const val KEY_STACKTRACE = "stacktrace"
private const val MAX_STACKTRACE_LENGTH = 32 * 1024
private const val TRACE_GAP = "\n… [middle of stack trace omitted] …\n"

// R8 的长帧名容易挤掉最下方的触发调用和 Caused by，超限时保留首尾。
internal fun String.boundedCrashTrace(): String {
    if (length <= MAX_STACKTRACE_LENGTH) return this
    val keep = (MAX_STACKTRACE_LENGTH - TRACE_GAP.length) / 2
    val headEnd = lastIndexOf('\n', keep).takeIf { it >= keep / 2 }
        ?: if (this[keep].isLowSurrogate()) keep - 1 else keep
    val tailStart = indexOf('\n', length - keep).takeIf { it in 0 until length - keep / 2 }
        ?.plus(1) ?: if (this[length - keep].isLowSurrogate()) length - keep + 1 else length - keep
    return take(headEnd) + TRACE_GAP + substring(tailStart)
}

object CrashHandler {
    fun install(context: Context) {
        val appContext = context.applicationContext
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(TAG, "Uncaught exception on thread ${thread.name}", throwable)
            markCrashed(appContext, thread, throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    fun hasCrashed(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CRASHED, false)
    }

    fun getStackTrace(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STACKTRACE, null)
    }

    fun clearCrashed(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { remove(KEY_CRASHED).remove(KEY_STACKTRACE) }
    }

    private fun markCrashed(context: Context, thread: Thread, throwable: Throwable) {
        val stackTrace = buildString {
            appendLine("Thread: ${thread.name}")
            appendLine(throwable.stackTraceToString())
        }.boundedCrashTrace()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) {
                putBoolean(KEY_CRASHED, true)
                putString(KEY_STACKTRACE, stackTrace)
            } // commit() 同步写入，确保崩溃前写完
    }
}
