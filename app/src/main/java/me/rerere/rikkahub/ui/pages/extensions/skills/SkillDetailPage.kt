package me.rerere.rikkahub.ui.pages.extensions.skills

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import me.rerere.rikkahub.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.FolderOpen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.fileSizeToString
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

@Composable
fun SkillDetailPage(skillName: String) {
    val vm = koinViewModel<SkillDetailVM>()
    LaunchedEffect(skillName) { vm.init(skillName) }

    val tree by vm.tree.collectAsStateWithLifecycle()
    val readOnly by vm.readOnly.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val toaster = LocalToaster.current

    var editingFile by remember { mutableStateOf<SkillFile?>(null) }
    var editSessionId by remember { mutableIntStateOf(0) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var addSessionId by rememberSaveable { mutableIntStateOf(0) }
    var deleteTarget by remember { mutableStateOf<SkillFile?>(null) }
    val deleteFailedMsg = stringResource(R.string.skill_detail_page_delete_failed)

    val dismissEdit = {
        editSessionId++
        editingFile = null
    }
    val dismissAdd = {
        addSessionId++
        showAddDialog = false
    }

    val scrollState = rememberScrollState()
    var previousScrollOffset by remember { mutableIntStateOf(0) }
    val fabVisible by remember {
        derivedStateOf {
            val delta = scrollState.value - previousScrollOffset
            previousScrollOffset = scrollState.value
            delta <= 0
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(skillName) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = fabVisible && !readOnly,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
            ) {
                FloatingActionButton(
                    onClick = {
                        addSessionId++
                        showAddDialog = true
                    }
                ) {
                    Icon(HugeIcons.Add01, contentDescription = null)
                }
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(innerPadding + PaddingValues(16.dp)),
        ) {
            // 整棵文件树放在一个圆角容器里，行的点击水波纹跟着容器的圆角裁剪
            if (tree.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = CustomColors.listItemColors.containerColor,
                ) {
                    Column {
                        FileTree(
                            nodes = tree,
                            depth = 0,
                            readOnly = readOnly,
                            onEdit = { file ->
                                editSessionId++
                                editingFile = file
                            },
                            onDelete = { deleteTarget = it },
                        )
                    }
                }
            }
        }
    }

    editingFile?.let { skillFile ->
        key(editSessionId, skillFile.relativePath) {
            val activeSessionId = editSessionId
            EditFileDialog(
                skillFile = skillFile,
                readOnly = readOnly,
                initialContent = remember(skillFile.relativePath, activeSessionId) { vm.readFile(skillFile) },
                onDismiss = dismissEdit,
                onConfirm = { content, onFinished ->
                    vm.saveFile(skillFile.relativePath, content) { error ->
                        val isCurrentSession =
                            editingFile?.relativePath == skillFile.relativePath &&
                                editSessionId == activeSessionId
                        if (error != null) {
                            toaster.show(error)
                        }
                        if (isCurrentSession) {
                            onFinished(error)
                        }
                    }
                },
            )
        }
    }

    if (showAddDialog) {
        key(addSessionId) {
            val activeSessionId = addSessionId
            AddFileDialog(
                onDismiss = dismissAdd,
                onConfirm = { fileName, content, onFinished ->
                    vm.saveFile(fileName, content) { error ->
                        val isCurrentSession = showAddDialog && addSessionId == activeSessionId
                        if (error != null) {
                            toaster.show(error)
                        }
                        if (isCurrentSession) {
                            onFinished(error)
                        }
                    }
                },
            )
        }
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.skill_detail_page_delete_file),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            deleteTarget?.let { skillFile ->
                vm.deleteFile(skillFile) { success ->
                    if (!success) toaster.show(deleteFailedMsg)
                }
            }
            deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
        destructive = true,
    ) {
        Text(stringResource(R.string.skill_detail_page_delete_confirm, deleteTarget?.relativePath ?: ""))
    }
}

@Composable
private fun FileTree(
    nodes: List<SkillFileNode>,
    depth: Int,
    readOnly: Boolean,
    onEdit: (SkillFile) -> Unit,
    onDelete: (SkillFile) -> Unit,
) {
    nodes.fastForEach { node ->
        when (node) {
            is SkillFileNode.FileNode -> FileItem(
                skillFile = node.skillFile,
                depth = depth,
                readOnly = readOnly,
                onEdit = { onEdit(node.skillFile) },
                onDelete = { onDelete(node.skillFile) },
            )

            is SkillFileNode.DirNode -> DirItem(
                node = node,
                depth = depth,
                readOnly = readOnly,
                onEdit = onEdit,
                onDelete = onDelete,
            )
        }
    }
}

// 每深一层缩进这么多
private val TreeIndent = 24.dp

@Composable
private fun FileItem(
    skillFile: SkillFile,
    depth: Int,
    readOnly: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    // SKILL.md 是技能的入口文件，不能删
    val deletable = !readOnly && skillFile.relativePath != "SKILL.md"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp + TreeIndent * depth, end = if (deletable) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CardGroupIcon(HugeIcons.File02)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = skillFile.name,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = skillFile.size.fileSizeToString(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (deletable) {
            ItemActionMenu(
                actions = listOf(
                    ItemAction(
                        text = stringResource(R.string.delete),
                        icon = HugeIcons.Delete01,
                        destructive = true,
                        onClick = onDelete,
                    ),
                )
            )
        }
    }
}

@Composable
private fun DirItem(
    node: SkillFileNode.DirNode,
    depth: Int,
    readOnly: Boolean,
    onEdit: (SkillFile) -> Unit,
    onDelete: (SkillFile) -> Unit,
) {
    var expanded by rememberSaveable(node.relativePath) { mutableStateOf(false) }
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .heightIn(min = 64.dp)
                .padding(start = 16.dp + TreeIndent * depth, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CardGroupIcon(
                icon = if (expanded) HugeIcons.FolderOpen else HugeIcons.Folder01,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
            )
            Icon(
                imageVector = HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(arrowRotation),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column {
                FileTree(
                    nodes = node.children,
                    depth = depth + 1,
                    readOnly = readOnly,
                    onEdit = onEdit,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
private fun EditFileDialog(
    skillFile: SkillFile,
    readOnly: Boolean,
    initialContent: String,
    onDismiss: () -> Unit,
    onConfirm: (content: String, onFinished: (String?) -> Unit) -> Unit,
) {
    var content by remember(skillFile.relativePath) { mutableStateOf(initialContent) }
    var isSaving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var requestToken by remember { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()

    val handleDismiss = {
        requestToken++
        isSaving = false
        onDismiss()
    }

    val handleConfirm = {
        if (!readOnly && !isSaving) {
            val token = ++requestToken
            isSaving = true
            saveError = null
            onConfirm(content) { error ->
                if (token != requestToken) return@onConfirm
                isSaving = false
                if (error == null) {
                    handleDismiss()
                } else {
                    saveError = error
                }
            }
        }
    }

    EditorSheet(
        page = 0,
        onDismiss = handleDismiss,
        dismissEnabled = !isSaving,
        hasUnsavedChanges = !readOnly && content != initialContent,
    ) {
        EditorPage(
            title = skillFile.relativePath,
            subtitle = if (readOnly) stringResource(R.string.skill_detail_page_builtin_readonly) else null,
            onCancel = handleDismiss,
            cancelEnabled = !isSaving,
            onConfirm = if (readOnly) null else handleConfirm,
            confirmEnabled = !isSaving,
            confirmText = stringResource(R.string.skill_detail_page_save),
            cancelText = stringResource(
                if (readOnly) R.string.skill_detail_page_close else R.string.cancel
            ),
            scrollState = scrollState,
        ) {
            OutlinedTextField(
                value = content,
                onValueChange = {
                    content = it
                    if (saveError != null) saveError = null
                },
                readOnly = readOnly,
                enabled = readOnly || !isSaving,
                label = { Text(stringResource(R.string.skill_detail_page_content)) },
                minLines = 12,
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )

            if (saveError != null) {
                SkillFileErrorBanner(message = saveError.orEmpty())
            }
        }
    }
}

@Composable
private fun AddFileDialog(
    onDismiss: () -> Unit,
    onConfirm: (fileName: String, content: String, onFinished: (String?) -> Unit) -> Unit,
) {
    var fileName by rememberSaveable { mutableStateOf("") }
    var content by rememberSaveable { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var requestToken by remember { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()
    val fileNameError = fileName.isNotBlank() && (fileName.contains('\\'))
    val canConfirm = fileName.isNotBlank() && !fileNameError && !isCreating

    val handleDismiss = {
        requestToken++
        isCreating = false
        onDismiss()
    }

    val handleConfirm = {
        if (canConfirm) {
            val token = ++requestToken
            isCreating = true
            createError = null
            onConfirm(fileName.trim(), content) { error ->
                if (token != requestToken) return@onConfirm
                isCreating = false
                if (error == null) {
                    handleDismiss()
                } else {
                    createError = error
                }
            }
        }
    }

    EditorSheet(
        page = 0,
        onDismiss = handleDismiss,
        dismissEnabled = !isCreating,
        hasUnsavedChanges = fileName.isNotEmpty() || content.isNotEmpty(),
    ) {
        EditorPage(
            title = stringResource(R.string.skill_detail_page_new_file),
            onCancel = handleDismiss,
            cancelEnabled = !isCreating,
            onConfirm = handleConfirm,
            confirmEnabled = canConfirm,
            confirmText = stringResource(R.string.skill_detail_page_create),
            cancelText = stringResource(R.string.cancel),
            scrollState = scrollState,
        ) {
            OutlinedTextField(
                value = fileName,
                onValueChange = {
                    fileName = it
                    if (createError != null) createError = null
                },
                enabled = !isCreating,
                label = { Text(stringResource(R.string.skill_detail_page_file_name)) },
                placeholder = { Text("examples/basic.md", fontFamily = FontFamily.Monospace) },
                supportingText = {
                    if (fileNameError) Text(
                        stringResource(R.string.skill_detail_page_file_name_invalid),
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                isError = fileNameError,
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = content,
                onValueChange = {
                    content = it
                    if (createError != null) createError = null
                },
                enabled = !isCreating,
                label = { Text(stringResource(R.string.skill_detail_page_content)) },
                minLines = 10,
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )

            if (createError != null) {
                SkillFileErrorBanner(message = createError.orEmpty())
            }
        }
    }
}

@Composable
private fun SkillFileErrorBanner(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Alert01,
                contentDescription = null,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
