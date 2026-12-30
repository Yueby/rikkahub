package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import me.rerere.bettertext.text.BetterSelectionContainer
import me.rerere.rikkahub.R

private val LocalInSelectionContainer = staticCompositionLocalOf { false }

/**
 * 让 [content] 里的 BetterText 可以长按选择。
 *
 * 已经在一个选择容器里时直接并入外层，比如消息里的代码块，这样代码能和正文连着选；
 * 不在时（如更新日志里的代码块）自己建一个。不要在这里面再套 `BetterSelectionContainer`，
 * 里层的容器会把文字从外层拿走。
 */
@Composable
fun SelectableContent(
    onQuoteSelection: ((String) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (LocalInSelectionContainer.current) {
        content()
        return
    }
    if (onQuoteSelection == null) {
        BetterSelectionContainer {
            CompositionLocalProvider(LocalInSelectionContainer provides true, content = content)
        }
        return
    }
    val view = LocalView.current
    val baseClipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val quoteLabel = stringResource(R.string.chat_message_quote_and_ask)
    val currentOnQuote by rememberUpdatedState(onQuoteSelection)
    val quoteClipboard = remember(baseClipboard) { QuoteInterceptingClipboard(baseClipboard) }
    val toolbar = remember(view, quoteClipboard, scope) {
        QuoteTextToolbar(view, quoteLabel, true) { triggerCopy, finish ->
            val consumer: (String?) -> Unit = { selected ->
                extractQuoteAndClearSelection(
                    selectedText = selected,
                    clearSelection = {},
                    onQuote = { quote -> currentOnQuote(quote) },
                )
            }
            quoteClipboard.armNextCopyForQuote(consumer)
            triggerCopy()
            finish()
            scope.launch { quoteClipboard.disarmQuote(consumer) }
        }
    }
    SideEffect {
        toolbar.quoteLabel = quoteLabel
    }
    DisposableEffect(toolbar, quoteClipboard) {
        onDispose {
            quoteClipboard.clearPendingQuote()
            toolbar.hide()
        }
    }
    CompositionLocalProvider(
        LocalClipboard provides quoteClipboard,
        LocalTextToolbar provides toolbar,
    ) {
        BetterSelectionContainer {
            CompositionLocalProvider(
                LocalClipboard provides baseClipboard,
                LocalInSelectionContainer provides true,
                content = content,
            )
        }
    }
}
