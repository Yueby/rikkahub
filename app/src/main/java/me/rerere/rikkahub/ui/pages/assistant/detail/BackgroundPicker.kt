package me.rerere.rikkahub.ui.pages.assistant.detail

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ui.ImageSourcePickerSheet
import org.koin.compose.koinInject

@Composable
fun BackgroundPicker(
    modifier: Modifier = Modifier,
    background: String?,
    backgroundOpacity: Float = 1.0f,
    onUpdate: (String?) -> Unit
) {
    val filesManager: FilesManager = koinInject()
    val scope = rememberCoroutineScope()
    var showPickOption by remember { mutableStateOf(false) }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            scope.launch {
                val localUris = filesManager.createChatFilesByContents(listOf(it))
                localUris.firstOrNull()?.let { localUri ->
                    onUpdate(localUri.toString())
                }
            }
        }
    }

    val previewOpacity = backgroundOpacity.coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (background != null) {
            AsyncImage(
                model = background,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .alpha(previewOpacity)
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = {
                    showPickOption = true
                },
            ) {
                Icon(
                    imageVector = HugeIcons.Image02,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    text = if (background != null) {
                        stringResource(R.string.assistant_page_change_background)
                    } else {
                        stringResource(R.string.assistant_page_select_background)
                    }
                )
            }
            if (background != null) {
                TextButton(
                    onClick = {
                        onUpdate(null)
                    }
                ) {
                    Text(stringResource(R.string.assistant_page_remove))
                }
            }
        }
    }

    if (showPickOption) {
        ImageSourcePickerSheet(
            title = stringResource(R.string.assistant_page_select_background),
            cancelText = stringResource(R.string.assistant_page_cancel),
            galleryLabel = stringResource(R.string.assistant_page_select_from_gallery),
            urlOptionLabel = stringResource(R.string.assistant_page_enter_image_url),
            urlPageTitle = stringResource(R.string.assistant_page_enter_image_url),
            urlFieldLabel = stringResource(R.string.assistant_page_image_url),
            urlConfirmText = stringResource(R.string.assistant_page_confirm),
            onDismiss = { showPickOption = false },
            onPickGallery = { imagePickerLauncher.launch("image/*") },
            onConfirmUrl = { url -> onUpdate(url) },
            clearLabel = if (background != null) {
                stringResource(R.string.assistant_page_remove_background)
            } else {
                null
            },
            clearIcon = HugeIcons.Delete01,
            clearIsDestructive = true,
            onClear = if (background != null) {
                { onUpdate(null) }
            } else {
                null
            },
        )
    }
}
