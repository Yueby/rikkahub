package me.rerere.rikkahub.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashHandlerTest {
    @Test
    fun keepsFocusCallerBeyondOldLimit() {
        val trace = "Thread: main\n" + "\tat androidx.compose.runtime.CompositionImpl.composeContent()\n".repeat(150) +
            "\tat android.view.ViewGroup.removeViewInternal()\n"
        assertTrue(trace.length > 8000)
        assertEquals(trace, trace.boundedCrashTrace())
    }

    @Test
    fun oversizedTraceKeepsCompleteFramesAndRootCause() {
        val frame = "\tat androidx.compose.ui.AndroidComposeView.requestFocus()"
        val trace = "Thread: main\n" + "$frame\n".repeat(2000) + "Caused by: root cause"
        val saved = trace.boundedCrashTrace()
        assertTrue(saved.length <= 32 * 1024)
        assertTrue(saved.startsWith("Thread: main\n$frame"))
        assertTrue(saved.contains("$frame\n… [middle of stack trace omitted] …\n$frame"))
        assertTrue(saved.endsWith("Caused by: root cause"))
    }

    @Test
    fun hugeSingleLineDoesNotSplitUnicodeCharacters() {
        val trace = "🔍".repeat(40000)
        for (prefix in listOf("", "a")) {
            val saved = (prefix + trace).boundedCrashTrace()
            assertTrue(saved.length <= 32 * 1024)
            assertTrue(Charsets.UTF_8.newEncoder().canEncode(saved))
        }
    }
}
