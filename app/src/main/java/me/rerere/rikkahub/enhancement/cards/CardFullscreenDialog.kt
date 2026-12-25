package me.rerere.rikkahub.enhancement.cards

import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.WebDesign01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.ui.components.Tooltip

@Composable
internal fun CardFullscreenDialog(
    piece: MessagePiece.HtmlCard,
    cardKey: CardKey,
    config: CardRenderConfig,
    onDismiss: () -> Unit,
) {
    var source by rememberSaveable(cardKey.contentHash) { mutableStateOf(false) }
    var reloadEpoch by rememberSaveable(cardKey.contentHash) { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val context = LocalContext.current
        val darkMode = LocalDarkMode.current
        val title = piece.localizedTitle()
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkMode
                isAppearanceLightNavigationBars = !darkMode
            }
        }
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 56.dp)
                            .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = HugeIcons.WebDesign01,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Tooltip(
                                tooltip = { Text(title) },
                            ) {
                                Text(
                                    text = title,
                                    modifier = Modifier.fillMaxWidth(),
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Box {
                            IconButton(
                                enabled = !exporting,
                                onClick = { menuExpanded = true },
                            ) {
                                if (exporting) {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        imageVector = HugeIcons.MoreVertical,
                                        contentDescription = stringResource(R.string.more_options),
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            DropdownMenuPopup(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                val itemCount = if (!source) 3 else 2
                                var itemIndex = 0
                                DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 1)) {
                                    if (!source) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.ex_card_share_image)) },
                                            enabled = webView != null && !exporting,
                                            onClick = {
                                                menuExpanded = false
                                                webView?.let { preview ->
                                                    exporting = true
                                                    scope.launch {
                                                        try {
                                                            val image = captureWebViewToPng(context, preview, title)
                                                            shareCardImage(context, image)
                                                        } catch (error: CancellationException) {
                                                            throw error
                                                        } catch (_: Exception) {
                                                            Toast.makeText(
                                                                context,
                                                                R.string.ex_card_share_image_failed,
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        } finally {
                                                            exporting = false
                                                        }
                                                    }
                                                }
                                            },
                                            shape = MenuDefaults.itemShape(index = itemIndex++, count = itemCount).shape,
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = HugeIcons.Share04,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (source) R.string.ex_card_return_to_preview else R.string.ex_card_view_source,
                                                ),
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            source = !source
                                        },
                                        shape = MenuDefaults.itemShape(index = itemIndex++, count = itemCount).shape,
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (source) HugeIcons.View else HugeIcons.Code,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.ex_card_reload)) },
                                        onClick = {
                                            menuExpanded = false
                                            reloadEpoch++
                                            source = false
                                        },
                                        shape = MenuDefaults.itemShape(index = itemIndex, count = itemCount).shape,
                                        leadingIcon = {
                                            Icon(
                                                imageVector = HugeIcons.Refresh03,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = HugeIcons.Cancel01,
                                contentDescription = stringResource(R.string.ex_card_close_fullscreen),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                val fullscreenSlotToken = remember(source) { Any() }
                SafeCardSlotLayout(
                    visible = true,
                    slotToken = fullscreenSlotToken,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentModifier = Modifier.fillMaxSize(),
                ) {
                    if (source) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                        ) {
                            CardSource(piece.html, language = piece.sourceLanguage)
                        }
                    } else {
                        CardPreview(
                            html = piece.html,
                            sourceLanguage = piece.sourceLanguage,
                            cardKey = cardKey,
                            config = config,
                            fullscreen = true,
                            modifier = Modifier.fillMaxSize(),
                            title = title,
                            reloadEpoch = reloadEpoch,
                            onWebViewChanged = { webView = it },
                        )
                    }
                }
            }
        }
    }
}
