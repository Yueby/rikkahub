package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 仅供内部 Compose UI 重组回归测试观测组件实际组合次数；生产环境默认为 null，无快照订阅与额外开销。
 */
internal val LocalChatRecompositionObserver = staticCompositionLocalOf<((String) -> Unit)?> { null }
