package me.rerere.rikkahub.ui.components.richtext

import android.content.ClipboardManager
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuoteTextToolbarTest {
    @Test
    fun ordersActiveItemsAndDetectsLayoutChanges() {
        val labels = linkedMapOf(
            SelectionMenuAction.AUTOFILL to "Autofill",
            SelectionMenuAction.SELECT_ALL to "Select all",
            SelectionMenuAction.CUT to "Cut",
            SelectionMenuAction.PASTE to "Paste",
            SelectionMenuAction.QUOTE to "Quote & ask",
            SelectionMenuAction.COPY to "Copy",
        )
        val expected = listOf(
            SelectionMenuItem(SelectionMenuAction.COPY, "Copy"),
            SelectionMenuItem(SelectionMenuAction.QUOTE, "Quote & ask"),
            SelectionMenuItem(SelectionMenuAction.PASTE, "Paste"),
            SelectionMenuItem(SelectionMenuAction.CUT, "Cut"),
            SelectionMenuItem(SelectionMenuAction.SELECT_ALL, "Select all"),
            SelectionMenuItem(SelectionMenuAction.AUTOFILL, "Autofill"),
        )

        assertEquals(expected, selectionMenuUpdate(emptyList(), labels))
        assertNull(selectionMenuUpdate(expected, labels))
        assertEquals(expected.drop(1), selectionMenuUpdate(expected, labels - SelectionMenuAction.COPY))
        assertEquals(
            expected.map { if (it.action == SelectionMenuAction.QUOTE) it.copy(label = "引用并提问") else it },
            selectionMenuUpdate(expected, labels + (SelectionMenuAction.QUOTE to "引用并提问")),
        )
    }

    @Test
    fun clearsSelectionBeforeQuoting() {
        val events = mutableListOf<String>()

        extractQuoteAndClearSelection("Selected text", { events += "clear" }, { events += it })

        assertEquals(listOf("clear", "Selected text"), events)
    }

    @Test
    fun normalizesWhitespaceAndLength() {
        val events = mutableListOf<String>()
        val text = "a".repeat(1_999)

        extractQuoteAndClearSelection("  $text😀 tail\n", { events += "clear" }, { events += it })

        assertEquals(listOf("clear", text), events)
    }

    @Test
    fun clearsBlankOrMissingSelectionWithoutQuoting() {
        for (text in listOf(null, " \n\t")) {
            val events = mutableListOf<String>()

            extractQuoteAndClearSelection(text, { events += "clear" }, { events += it })

            assertEquals(listOf("clear"), events)
        }
    }

    @Test
    fun interceptingClipboardCapturesOneShotQuoteWithoutTouchingSystemClipboard() = runTest {
        var delegateWrites = 0
        val delegate = object : Clipboard {
            override suspend fun getClipEntry(): ClipEntry? = null
            override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                delegateWrites++
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override val nativeClipboard: ClipboardManager
                get() = error("unused")
        }
        val quoted = mutableListOf<String?>()
        val clipboard = QuoteInterceptingClipboard(delegate) { "Quoted snippet" }

        // Unarmed copy goes directly to delegate
        clipboard.setClipEntry(null)
        assertEquals(1, delegateWrites)
        assertEquals(emptyList<String?>(), quoted)

        // Armed quote intercepts once and leaves delegate untouched
        val consumer: (String?) -> Unit = { quoted += it }
        clipboard.armNextCopyForQuote(consumer)
        clipboard.setClipEntry(null)
        assertEquals(1, delegateWrites)
        assertEquals(listOf("Quoted snippet"), quoted)

        // Automatically disarmed after one capture
        clipboard.setClipEntry(null)
        assertEquals(2, delegateWrites)

        // Stale disarm does not cancel a newer armed consumer
        val secondQuoted = mutableListOf<String?>()
        val newer: (String?) -> Unit = { secondQuoted += it }
        clipboard.armNextCopyForQuote(newer)
        clipboard.disarmQuote(consumer)
        clipboard.setClipEntry(null)
        assertEquals(2, delegateWrites)
        assertEquals(listOf("Quoted snippet"), secondQuoted)
    }

    @Test
    fun quoteEnabledAndLabelMutationsReflectInActiveMenuLabels() {
        val toolbar = QuoteTextToolbar(
            view = nullViewStub(),
            initialQuoteLabel = "Quote & ask",
            initialQuoteEnabled = false,
            onQuoteRequested = { _, _ -> },
        )
        // Simulate active copy & select-all callbacks without needing an Android Window
        val actionsField = QuoteTextToolbar::class.java.getDeclaredField("actions")
        actionsField.isAccessible = true
        actionsField.set(
            toolbar,
            mapOf(
                SelectionMenuAction.COPY to {},
                SelectionMenuAction.SELECT_ALL to {},
            ),
        )
        val resolver: (Int) -> String = { res ->
            when (res) {
                android.R.string.copy -> "Copy"
                android.R.string.selectAll -> "Select all"
                else -> ""
            }
        }

        // Disabled initially (e.g. while streaming)
        assertEquals(
            mapOf(
                SelectionMenuAction.COPY to "Copy",
                SelectionMenuAction.SELECT_ALL to "Select all",
            ),
            toolbar.currentMenuLabels(resolver),
        )

        // Enabling after streaming finishes must immediately expose Quote & ask
        toolbar.quoteEnabled = true
        toolbar.quoteLabel = "引用并提问"
        assertEquals(
            mapOf(
                SelectionMenuAction.COPY to "Copy",
                SelectionMenuAction.QUOTE to "引用并提问",
                SelectionMenuAction.SELECT_ALL to "Select all",
            ),
            toolbar.currentMenuLabels(resolver),
        )
    }

    private fun nullViewStub(): android.view.View {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(theUnsafe, android.view.View::class.java) as android.view.View
    }
}
