package me.rerere.rikkahub.ui.components.richtext

import android.content.ClipboardManager
import android.os.Build
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import me.rerere.rikkahub.data.ai.transformers.normalizedQuote

internal enum class SelectionMenuAction(val titleRes: Int) {
    COPY(android.R.string.copy),
    QUOTE(0),
    PASTE(android.R.string.paste),
    CUT(android.R.string.cut),
    SELECT_ALL(android.R.string.selectAll),
    AUTOFILL(android.R.string.autofill),
}

internal data class SelectionMenuItem(val action: SelectionMenuAction, val label: String)

internal fun selectionMenuUpdate(
    previous: List<SelectionMenuItem>,
    labels: Map<SelectionMenuAction, String>,
): List<SelectionMenuItem>? = SelectionMenuAction.entries.mapNotNull { action ->
    labels[action]?.let { SelectionMenuItem(action, it) }
}.takeUnless { it == previous }

internal fun extractQuoteAndClearSelection(
    selectedText: String?,
    clearSelection: () -> Unit,
    onQuote: (String) -> Unit,
) {
    val quote = selectedText?.normalizedQuote()
    clearSelection()
    quote?.let(onQuote)
}

internal class QuoteInterceptingClipboard(
    private val delegate: Clipboard,
    private val extractText: (ClipEntry?) -> String? = { clipEntry ->
        clipEntry?.clipData
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.text
            ?.toString()
    },
) : Clipboard {
    private var pendingQuoteConsumer: ((String?) -> Unit)? = null

    fun armNextCopyForQuote(consumer: (String?) -> Unit) {
        pendingQuoteConsumer = consumer
    }

    fun disarmQuote(consumer: (String?) -> Unit) {
        if (pendingQuoteConsumer === consumer) {
            pendingQuoteConsumer = null
        }
    }

    fun clearPendingQuote() {
        pendingQuoteConsumer = null
    }

    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val consumer = pendingQuoteConsumer
        if (consumer != null) {
            pendingQuoteConsumer = null
            consumer(extractText(clipEntry))
            return
        }
        delegate.setClipEntry(clipEntry)
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override val nativeClipboard: ClipboardManager
        get() = delegate.nativeClipboard
}

internal class QuoteTextToolbar(
    private val view: View,
    initialQuoteLabel: String,
    initialQuoteEnabled: Boolean = true,
    private val onQuoteRequested: ((triggerCopy: () -> Unit, finish: () -> Unit) -> Unit)?,
) : TextToolbar {
    private var actionMode: ActionMode? = null
    private var rect = Rect.Zero
    private var actions = emptyMap<SelectionMenuAction, (() -> Unit)?>()

    var quoteLabel = initialQuoteLabel
        set(value) {
            if (field == value) return
            field = value
            actionMode?.invalidate()
        }

    var quoteEnabled = initialQuoteEnabled
        set(value) {
            if (field == value) return
            field = value
            actionMode?.invalidate()
        }

    override val status: TextToolbarStatus
        get() = if (actionMode == null) TextToolbarStatus.Hidden else TextToolbarStatus.Shown

    internal fun currentMenuLabels(resolveLabel: (Int) -> String): Map<SelectionMenuAction, String> = buildMap {
        actions.forEach { (action, callback) ->
            if (callback == null) return@forEach
            if (action == SelectionMenuAction.AUTOFILL && Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
                return@forEach
            }
            put(action, resolveLabel(action.titleRes))
        }
        if (quoteEnabled && onQuoteRequested != null && actions[SelectionMenuAction.COPY] != null) {
            put(SelectionMenuAction.QUOTE, quoteLabel)
        }
    }

    private val callback = object : ActionMode.Callback2() {
        private var items = emptyList<SelectionMenuItem>()

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            items = emptyList()
            return onPrepareActionMode(mode, menu)
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val labels = currentMenuLabels(view.context::getString)
            items = selectionMenuUpdate(items, labels) ?: return false
            menu.clear()
            items.forEach { (action, label) ->
                menu.add(Menu.NONE, action.ordinal, action.ordinal, label)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            }
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val action = SelectionMenuAction.entries.getOrNull(item.itemId) ?: return false
            if (action == SelectionMenuAction.QUOTE) {
                val quote = onQuoteRequested ?: return false
                val copy = actions[SelectionMenuAction.COPY] ?: return false
                quote(copy, mode::finish)
            } else {
                val callback = actions[action] ?: return false
                callback()
                mode.finish()
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (actionMode === mode) actionMode = null
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
            outRect.set(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) = showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested, null)

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
        onAutofillRequested: (() -> Unit)?,
    ) {
        this.rect = rect
        actions = mapOf(
            SelectionMenuAction.COPY to onCopyRequested,
            SelectionMenuAction.PASTE to onPasteRequested,
            SelectionMenuAction.CUT to onCutRequested,
            SelectionMenuAction.SELECT_ALL to onSelectAllRequested,
            SelectionMenuAction.AUTOFILL to onAutofillRequested,
        )
        val mode = actionMode
        if (mode == null) {
            actionMode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        } else {
            mode.invalidate()
            mode.invalidateContentRect()
        }
    }

    override fun hide() {
        val mode = actionMode
        actionMode = null
        actions = emptyMap()
        mode?.finish()
    }
}
