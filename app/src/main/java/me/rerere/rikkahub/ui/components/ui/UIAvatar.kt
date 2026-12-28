package me.rerere.rikkahub.ui.components.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Edit03
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.InLove
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.ui.components.ai.useCropLauncher
import me.rerere.rikkahub.ui.hooks.rememberAvatarShape
import me.rerere.rikkahub.utils.Emoji
import org.koin.compose.koinInject
import java.security.MessageDigest
import kotlin.math.abs

@Composable
fun TextAvatar(
    text: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    color: Color = MaterialTheme.colorScheme.secondaryContainer
) {
    Box(
        modifier = modifier
            .then(Modifier.size(32.dp))
            .clip(shape = rememberAvatarShape(loading))
            .background(color),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text.take(1).uppercase(),
            color = contentColorFor(color),
            maxLines = 1,
            overflow = TextOverflow.Clip,
            autoSize = TextAutoSize.StepBased(
                minFontSize = 8.sp,
                maxFontSize = 32.sp,
                stepSize = 1.sp
            ),
            lineHeight = 0.8.em
        )
    }
}

@Composable
fun UIAvatar(
    name: String,
    value: Avatar,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    shape: Shape = rememberAvatarShape(loading),
    onUpdate: ((Avatar) -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val filesManager: FilesManager = koinInject()
    var showPickOption by remember { mutableStateOf(false) }

    suspend fun saveAvatarImage(uri: Uri) {
        val localUris = filesManager.createChatFilesByContents(listOf(uri))
        localUris.firstOrNull()?.let { localUri ->
            onUpdate?.invoke(Avatar.Image(localUri.toString()))
        }
    }

    val launchImageCrop = useCropLauncher(
        onCroppedImageReady = { croppedUri ->
            saveAvatarImage(croppedUri)
        },
        aspectRatio = 1f,
    )

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let(launchImageCrop)
    }

    Box(modifier = modifier.then(Modifier.size(32.dp))) {
        Surface(
            shape = shape,
            modifier = Modifier.fillMaxSize(),
            onClick = {
                onClick?.invoke()
                if (onUpdate != null) showPickOption = true
            },
            tonalElevation = 4.dp,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize()
            ) {
                when (value) {
                    is Avatar.Image -> {
                        AsyncImage(
                            model = value.url,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }

                    is Avatar.Emoji -> {
                        Text(
                            text = value.content,
                            autoSize = TextAutoSize.StepBased(
                                minFontSize = 15.sp,
                                // 大头像里表情跟着放大，小头像保持原来的 30sp 上限
                                maxFontSize = maxOf(30f, maxWidth.value * 0.45f).sp,
                            ),
                            lineHeight = 0.8.em,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(5.dp)
                        )
                    }

                    is Avatar.Dummy -> {
                        ProceduralAvatar(
                            name = name,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // Show edit icon when editable
        if (onUpdate != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    // 角标跟着头像一起变大，小头像保底 14dp
                    .sizeIn(minWidth = 14.dp, minHeight = 14.dp)
                    .fillMaxSize(0.3f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HugeIcons.Edit03,
                    contentDescription = stringResource(R.string.edit),
                    modifier = Modifier.fillMaxSize(0.6f),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }

    if (showPickOption && onUpdate != null) {
        ImageSourcePickerSheet(
            title = stringResource(R.string.avatar_change_avatar),
            cancelText = stringResource(R.string.avatar_cancel),
            galleryLabel = stringResource(R.string.avatar_pick_image),
            urlOptionLabel = stringResource(R.string.avatar_input_url),
            urlPageTitle = stringResource(R.string.avatar_url_dialog_title),
            urlFieldLabel = stringResource(R.string.avatar_url_hint),
            urlConfirmText = stringResource(R.string.avatar_url_confirm),
            onDismiss = { showPickOption = false },
            onPickGallery = { imagePickerLauncher.launch("image/*") },
            onConfirmUrl = { url -> onUpdate(Avatar.Image(url)) },
            emojiOptionLabel = stringResource(R.string.avatar_pick_emoji),
            onSelectEmoji = { emoji -> onUpdate(Avatar.Emoji(content = emoji.emoji)) },
            clearLabel = stringResource(R.string.avatar_reset),
            clearIcon = HugeIcons.Refresh03,
            clearIsDestructive = false,
            onClear = { onUpdate(Avatar.Dummy) },
        )
    }
}

private const val IMAGE_PICKER_PAGE_SOURCE = 0
private const val IMAGE_PICKER_PAGE_URL = 1
private const val IMAGE_PICKER_PAGE_EMOJI = 2

@Composable
internal fun ImageSourcePickerSheet(
    title: String,
    cancelText: String,
    galleryLabel: String,
    urlOptionLabel: String,
    urlPageTitle: String,
    urlFieldLabel: String,
    urlConfirmText: String,
    onDismiss: () -> Unit,
    onPickGallery: () -> Unit,
    onConfirmUrl: (String) -> Unit,
    urlPlaceholder: String = "https://example.com/image.jpg",
    emojiOptionLabel: String? = null,
    onSelectEmoji: ((Emoji) -> Unit)? = null,
    clearLabel: String? = null,
    clearIcon: ImageVector = HugeIcons.Delete01,
    clearIsDestructive: Boolean = false,
    onClear: (() -> Unit)? = null,
) {
    var page by rememberSaveable { mutableIntStateOf(IMAGE_PICKER_PAGE_SOURCE) }
    var urlInput by rememberSaveable { mutableStateOf("") }
    var applied by remember { mutableStateOf(false) }

    val sourceScrollState = rememberScrollState()
    val urlScrollState = rememberScrollState()
    val emojiScrollState = rememberScrollState()

    val backToSource: () -> Unit = { page = IMAGE_PICKER_PAGE_SOURCE }

    fun applyOnce(action: () -> Unit) {
        if (applied) return
        applied = true
        onDismiss()
        action()
    }

    EditorSheet(
        page = page,
        onDismiss = onDismiss,
        onBack = if (page != IMAGE_PICKER_PAGE_SOURCE) backToSource else null,
        hasUnsavedChanges = page == IMAGE_PICKER_PAGE_URL && urlInput.isNotEmpty(),
    ) { targetPage ->
        when {
            targetPage == IMAGE_PICKER_PAGE_URL -> {
                val trimmedUrl = urlInput.trim()
                val canConfirmUrl = trimmedUrl.isNotEmpty() && !applied
                val confirmUrl: () -> Unit = {
                    if (page == IMAGE_PICKER_PAGE_URL && canConfirmUrl) {
                        applyOnce { onConfirmUrl(trimmedUrl) }
                    }
                }
                EditorPage(
                    title = urlPageTitle,
                    subtitle = title,
                    onCancel = backToSource,
                    onConfirm = confirmUrl,
                    confirmEnabled = canConfirmUrl,
                    confirmText = urlConfirmText,
                    cancelText = cancelText,
                    isChild = true,
                    scrollState = urlScrollState,
                ) {
                    val confirm = LocalEditorPageConfirm.current
                    OutlinedTextField(
                        shape = MaterialTheme.shapes.medium,
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text(urlFieldLabel) },
                        placeholder = { Text(urlPlaceholder) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { confirm() },
                        ),
                    )
                }
            }

            targetPage == IMAGE_PICKER_PAGE_EMOJI && emojiOptionLabel != null && onSelectEmoji != null -> {
                EditorPage(
                    title = emojiOptionLabel,
                    subtitle = title,
                    onCancel = backToSource,
                    cancelText = cancelText,
                    isChild = true,
                    scrollState = emojiScrollState,
                ) {
                    EmojiPicker(
                        onEmojiSelected = { emoji ->
                            if (page == IMAGE_PICKER_PAGE_EMOJI) {
                                applyOnce { onSelectEmoji(emoji) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            else -> {
                EditorPage(
                    title = title,
                    onCancel = {
                        if (page == IMAGE_PICKER_PAGE_SOURCE) onDismiss()
                    },
                    cancelText = cancelText,
                    isChild = false,
                    scrollState = sourceScrollState,
                ) {
                    CardGroup {
                        item(
                            onClick = {
                                if (page == IMAGE_PICKER_PAGE_SOURCE) applyOnce(onPickGallery)
                            },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.Image02,
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            },
                            headlineContent = { Text(galleryLabel) },
                        )
                        if (emojiOptionLabel != null && onSelectEmoji != null) {
                            item(
                                onClick = {
                                    if (page == IMAGE_PICKER_PAGE_SOURCE) page = IMAGE_PICKER_PAGE_EMOJI
                                },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.InLove,
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                },
                                trailingContent = {
                                    Icon(
                                        imageVector = HugeIcons.ArrowRight01,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                headlineContent = { Text(emojiOptionLabel) },
                            )
                        }
                        item(
                            onClick = {
                                if (page == IMAGE_PICKER_PAGE_SOURCE) {
                                    urlInput = ""
                                    page = IMAGE_PICKER_PAGE_URL
                                }
                            },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.Link01,
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                            trailingContent = {
                                Icon(
                                    imageVector = HugeIcons.ArrowRight01,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            headlineContent = { Text(urlOptionLabel) },
                        )
                    }

                    if (clearLabel != null && onClear != null) {
                        CardGroup {
                            item(
                                onClick = {
                                    if (page == IMAGE_PICKER_PAGE_SOURCE) applyOnce(onClear)
                                },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = clearIcon,
                                        containerColor = if (clearIsDestructive) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                        },
                                        contentColor = if (clearIsDestructive) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        text = clearLabel,
                                        color = if (clearIsDestructive) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProceduralAvatar(name: String, modifier: Modifier = Modifier) {
    val (fromColor, toColor) = remember(name) {
        vercelAvatarColors(name.ifBlank { "?" })
    }
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(fromColor, toColor),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height)
            )
        )
    }
}

private fun vercelAvatarColors(name: String): Pair<Color, Color> {
    val bytes = MessageDigest.getInstance("SHA-1").digest(name.toByteArray(Charsets.UTF_8))
    val sum = bytes.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) }
    val hue = (sum % 360).toFloat()
    return Pair(
        hslToColor(hue, 0.65f, 0.55f),
        hslToColor((hue + 120f) % 360f, 0.65f, 0.55f)
    )
}

private fun hslToColor(h: Float, s: Float, l: Float): Color {
    val c = (1f - abs(2f * l - 1f)) * s
    val hPrime = h / 60f
    val x = c * (1f - abs(hPrime % 2f - 1f))
    val (r1, g1, b1) = when {
        hPrime < 1f -> Triple(c, x, 0f)
        hPrime < 2f -> Triple(x, c, 0f)
        hPrime < 3f -> Triple(0f, c, x)
        hPrime < 4f -> Triple(0f, x, c)
        hPrime < 5f -> Triple(x, 0f, c)
        else        -> Triple(c, 0f, x)
    }
    val m = l - c / 2f
    return Color(r1 + m, g1 + m, b1 + m)
}

@Preview(showBackground = true)
@Composable
private fun PreviewUIAvatar() {
    var loading by remember { mutableStateOf(true) }
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        UIAvatar(
            name = "John Doe",
            value = Avatar.Dummy,
            loading = false
        )

        UIAvatar(
            name = "John Doe",
            value = Avatar.Dummy,
            loading = loading,
        )

        Button(
            onClick = {
                loading = !loading
            }
        ) {
            Text("Toggle Loading")
        }
    }
}
