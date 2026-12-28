package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.Codesandbox
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FolderCode
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.LocalEditorPageConfirm
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

@Composable
fun WorkspacePage(vm: WorkspaceVM = koinViewModel()) {
    val navController = LocalNavController.current
    val workspaces by vm.workspaces.collectAsStateWithLifecycle()
    val deleteFailure by vm.deleteFailure.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var showTypeSheet by rememberSaveable { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<WorkspaceEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<WorkspaceEntity?>(null) }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.workspace_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showTypeSheet = true }) {
                Icon(HugeIcons.Add01, contentDescription = null)
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (workspaces.isEmpty()) {
                item {
                    ExtensionEmptyState(
                        message = stringResource(R.string.workspace_page_empty),
                        description = stringResource(R.string.workspace_page_empty_desc),
                        icon = HugeIcons.FolderCode,
                    )
                }
            }

            items(workspaces, key = { it.id }) { workspace ->
                WorkspaceItem(
                    workspace = workspace,
                    onRename = { editTarget = workspace },
                    onDelete = { deleteTarget = workspace },
                    onOpen = { navController.navigate(Screen.WorkspaceDetail(workspace.id)) },
                )
            }
        }
    }

    if (showTypeSheet) {
        CreateWorkspaceSheet(
            existingNames = workspaces.map { it.name.trim() }.toSet(),
            onDismiss = { showTypeSheet = false },
            onCreateLocal = { name ->
                vm.create(name)
                showTypeSheet = false
            },
            onOpenSshEditor = {
                showTypeSheet = false
                navController.navigate(Screen.WorkspaceSshEditor())
            },
            onOpenSandboxEditor = {
                showTypeSheet = false
                navController.navigate(Screen.WorkspaceSandboxEditor())
            },
        )
    }

    editTarget?.let { workspace ->
        EditWorkspaceSheet(
            workspace = workspace,
            existingNames = workspaces.filter { it.id != workspace.id }.map { it.name.trim() }.toSet(),
            onDismiss = { editTarget = null },
            onConfirm = { name ->
                vm.rename(workspace, name)
                editTarget = null
            },
        )
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.workspace_page_delete),
        confirmText = stringResource(R.string.common_delete),
        dismissText = stringResource(R.string.common_cancel),
        onConfirm = {
            deleteTarget?.let { vm.delete(it) }
            deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
        destructive = true,
    ) {
        Text(
            stringResource(
                if (deleteTarget?.isSandbox() == true) {
                    R.string.workspace_sandbox_delete_confirm
                } else {
                    R.string.workspace_page_delete_confirm
                }
            )
        )
    }

    deleteFailure?.let { failure ->
        RikkaConfirmDialog(
            show = true,
            title = stringResource(R.string.workspace_sandbox_delete_failed),
            confirmText = stringResource(R.string.workspace_sandbox_delete_anyway),
            dismissText = stringResource(R.string.common_cancel),
            onConfirm = {
                vm.dismissDeleteFailure()
                vm.delete(failure.workspace, force = true)
            },
            onDismiss = vm::dismissDeleteFailure,
        ) {
            Text(
                stringResource(
                    R.string.workspace_sandbox_delete_failed_message,
                    failure.error.text(),
                    failure.workspace.sandboxId.orEmpty(),
                )
            )
        }
    }
}

@Composable
private fun WorkspaceItem(
    workspace: WorkspaceEntity,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit,
) {
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CardGroupIcon(
                when {
                    workspace.isSsh() -> HugeIcons.CloudServer
                    workspace.isSandbox() -> HugeIcons.Codesandbox
                    else -> HugeIcons.FolderCode
                }
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = workspace.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = workspace.statusLabel(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ItemActionMenu(
                actions = listOf(
                    ItemAction(
                        text = stringResource(R.string.common_rename),
                        icon = HugeIcons.PencilEdit01,
                        onClick = onRename,
                    ),
                    ItemAction(
                        text = stringResource(R.string.common_delete),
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
private fun CreateWorkspaceSheet(
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onCreateLocal: (String) -> Unit,
    onOpenSshEditor: () -> Unit,
    onOpenSandboxEditor: () -> Unit,
) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }
    val typeScrollState = rememberScrollState()
    val localScrollState = rememberScrollState()
    val trimmedName = name.trim()
    val isDuplicate = trimmedName.isNotEmpty() && trimmedName in existingNames
    val canConfirm = name.isNotBlank() && !isDuplicate

    EditorSheet(
        page = page,
        onDismiss = onDismiss,
        onBack = if (page == 1) {
            { page = 0 }
        } else {
            null
        },
        hasUnsavedChanges = page == 1 && name.isNotEmpty(),
    ) { targetPage ->
        when (targetPage) {
            0 -> EditorPage(
                title = stringResource(R.string.workspace_page_create),
                onCancel = {
                    if (page == 0) onDismiss()
                },
                cancelText = stringResource(R.string.common_cancel),
                scrollState = typeScrollState,
            ) {
                CardGroup {
                    item(
                        onClick = {
                            if (page == 0) {
                                name = ""
                                page = 1
                            }
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.FolderCode) },
                        supportingContent = { Text(stringResource(R.string.workspace_page_type_local_desc)) },
                        headlineContent = { Text(stringResource(R.string.workspace_page_type_local)) },
                    )
                    item(
                        onClick = {
                            if (page == 0) onOpenSshEditor()
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.CloudServer) },
                        supportingContent = { Text(stringResource(R.string.workspace_page_type_ssh_desc)) },
                        headlineContent = { Text(stringResource(R.string.workspace_page_type_ssh)) },
                    )
                    item(
                        onClick = {
                            if (page == 0) onOpenSandboxEditor()
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Codesandbox) },
                        supportingContent = { Text(stringResource(R.string.workspace_page_type_sandbox_desc)) },
                        headlineContent = { Text(stringResource(R.string.workspace_page_type_sandbox)) },
                    )
                }
            }

            else -> EditorPage(
                title = stringResource(R.string.workspace_page_type_local),
                subtitle = stringResource(R.string.workspace_page_create),
                onCancel = {
                    if (page == 1) page = 0
                },
                onConfirm = {
                    if (page == 1 && canConfirm) onCreateLocal(trimmedName)
                },
                confirmEnabled = canConfirm,
                confirmText = stringResource(R.string.common_save),
                cancelText = stringResource(R.string.common_cancel),
                isChild = true,
                scrollState = localScrollState,
            ) {
                WorkspaceNameForm(
                    name = name,
                    onNameChange = { name = it },
                    isDuplicate = isDuplicate,
                )
            }
        }
    }
}

@Composable
private fun EditWorkspaceSheet(
    workspace: WorkspaceEntity,
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable(workspace.id) { mutableStateOf(workspace.name) }
    val scrollState = rememberScrollState()
    val trimmedName = name.trim()
    val isDuplicate = trimmedName.isNotEmpty() && trimmedName in existingNames
    val canConfirm = name.isNotBlank() && !isDuplicate

    EditorSheet(
        page = 0,
        onDismiss = onDismiss,
        hasUnsavedChanges = name != workspace.name,
    ) {
        EditorPage(
            title = stringResource(R.string.workspace_page_rename),
            onCancel = onDismiss,
            onConfirm = { onConfirm(trimmedName) },
            confirmEnabled = canConfirm,
            confirmText = stringResource(R.string.common_save),
            cancelText = stringResource(R.string.common_cancel),
            scrollState = scrollState,
        ) {
            WorkspaceNameForm(
                name = name,
                onNameChange = { name = it },
                isDuplicate = isDuplicate,
            )
        }
    }
}

@Composable
private fun WorkspaceNameForm(
    name: String,
    onNameChange: (String) -> Unit,
    isDuplicate: Boolean,
) {
    val confirm = LocalEditorPageConfirm.current
    OutlinedTextField(
        shape = MaterialTheme.shapes.medium,
        value = name,
        onValueChange = onNameChange,
        label = { Text(stringResource(R.string.workspace_page_name)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        isError = isDuplicate,
        supportingText = if (isDuplicate) {
            { Text(stringResource(R.string.workspace_page_name_duplicate)) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { confirm() }),
    )
}
