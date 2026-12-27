package me.rerere.rikkahub.ui.pages.extensions.skills

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.StringRes
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.data.skills.InvalidSkillDir
import me.rerere.rikkahub.data.skills.InvalidSkillReason
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.data.skills.SkillValidationError
import me.rerere.rikkahub.data.skills.SkillValidationException
import me.rerere.rikkahub.data.skills.SkillValidator
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.LocalEditorPageConfirm
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

@Composable
fun SkillsPage() {
    val navController = LocalNavController.current
    val vm = koinViewModel<SkillsVM>()
    val skills by vm.skills.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val toaster = LocalToaster.current
    val context = LocalContext.current
    var showImportSheet by rememberSaveable { mutableStateOf(false) }
    var importSheetSessionId by rememberSaveable { mutableIntStateOf(0) }
    val invalidSkillDirs by vm.invalidSkillDirs.collectAsStateWithLifecycle()
    var deleteTarget by remember { mutableStateOf<SkillMetadata?>(null) }
    var invalidDeleteTarget by remember { mutableStateOf<InvalidSkillDir?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredInvalidSkillDirs = remember(invalidSkillDirs, searchQuery) {
        invalidSkillDirs.filter { it.dirName.contains(searchQuery, ignoreCase = true) }
    }
    val filteredSkills = remember(skills, searchQuery) {
        if (searchQuery.isBlank()) {
            skills
        } else {
            skills.filter { skill ->
                skill.name.contains(searchQuery, ignoreCase = true) ||
                    skill.description.contains(searchQuery, ignoreCase = true)
            }
        }
    }
    val fileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        vm.importSkillFromFile(uri) { success, message ->
            if (success) {
                toaster.show(context.getString(R.string.skills_page_import_success, message))
            } else {
                toaster.show(context.getString(R.string.skills_page_import_failed, message))
            }
        }
    }

    val openImportSheet = {
        importSheetSessionId++
        showImportSheet = true
    }
    val dismissImportSheet = {
        importSheetSessionId++
        showImportSheet = false
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.skills_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = openImportSheet) {
                Icon(HugeIcons.Add01, contentDescription = null)
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 16.dp + 72.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (skills.isEmpty()) {
                item {
                    ExtensionEmptyState(
                        message = stringResource(R.string.skills_page_empty_title),
                        description = stringResource(R.string.skills_page_empty_hint),
                        icon = HugeIcons.Puzzle,
                    )
                }
            }

            if (skills.isNotEmpty()) {
                item(key = "search") {
                    TextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.skills_page_search_placeholder)) },
                        leadingIcon = {
                            Icon(HugeIcons.Search01, contentDescription = null)
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(HugeIcons.Cancel01, contentDescription = stringResource(R.string.skills_page_clear_search))
                                }
                            }
                        },
                        singleLine = true,
                        shape = CircleShape,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                }
            }

            if (skills.isNotEmpty() && filteredSkills.isEmpty()) {
                item(key = "no_result") {
                    Text(
                        text = stringResource(R.string.skills_page_search_no_result),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            items(filteredSkills, key = { it.skillDir.absolutePath }) { skill ->
                SkillCard(
                    skill = skill,
                    onClick = { navController.navigate(Screen.SkillDetail(skill.name)) },
                    onDelete = { deleteTarget = skill },
                )
            }

            // 空目录、缺少 SKILL.md 等无法识别的目录不会出现在技能列表里，单独列出供清理
            if (filteredInvalidSkillDirs.isNotEmpty()) {
                item(key = "invalid_skill_dirs") {
                    InvalidSkillDirsGroup(
                        dirs = filteredInvalidSkillDirs,
                        onDelete = { invalidDeleteTarget = it },
                    )
                }
            }
        }
    }

    if (showImportSheet) {
        key(importSheetSessionId) {
            SkillImportSheet(
                submission = vm.submission,
                onMessage = { toaster.show(it) },
                onDismiss = dismissImportSheet,
                onImportFromFile = {
                    dismissImportSheet()
                    fileImportLauncher.launch(
                        arrayOf(
                            "text/*",
                            "application/zip",
                            "application/x-zip-compressed",
                            "application/octet-stream",
                        )
                    )
                },
            )
        }
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.skills_page_delete_title),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            deleteTarget?.let { vm.deleteSkill(it) }
            deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
        destructive = true,
    ) {
        Text(stringResource(R.string.skills_page_delete_message, deleteTarget?.name ?: ""))
    }

    RikkaConfirmDialog(
        show = invalidDeleteTarget != null,
        title = stringResource(R.string.skills_page_delete_dir_title),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            invalidDeleteTarget?.let { vm.deleteInvalidSkillDir(it.dirName) }
            invalidDeleteTarget = null
        },
        onDismiss = { invalidDeleteTarget = null },
        destructive = true,
    ) {
        Text(stringResource(R.string.skills_page_delete_dir_message, invalidDeleteTarget?.dirName.orEmpty()))
    }
}

@Composable
private fun invalidSkillReasonText(reason: InvalidSkillReason): String = stringResource(
    when (reason) {
        InvalidSkillReason.MissingSkillMd -> R.string.skills_page_invalid_reason_missing_skill_md
        InvalidSkillReason.MissingName -> R.string.skills_page_invalid_reason_missing_name
        InvalidSkillReason.MissingDescription -> R.string.skills_page_invalid_reason_missing_description
        InvalidSkillReason.ReadFailed -> R.string.skills_page_invalid_reason_read_failed
    }
)

// 页面和 SkillsVM 的导入提示共用
@get:StringRes
internal val SkillValidationError.messageRes: Int
    get() = when (this) {
        SkillValidationError.MissingName -> R.string.skills_page_name_error
        SkillValidationError.NameHasSurroundingWhitespace -> R.string.skills_page_name_whitespace_error
        SkillValidationError.NameTooLong -> R.string.skills_page_name_too_long_error
        SkillValidationError.NameStartsWithDot -> R.string.skills_page_name_dot_error
        SkillValidationError.NameHasInvalidChars -> R.string.skills_page_name_invalid_chars_error
        SkillValidationError.MissingDescription -> R.string.skills_page_description_error
    }

internal val SkillValidationError.formatArgs: Array<Any>
    get() = if (this == SkillValidationError.NameTooLong) arrayOf(SkillValidator.MAX_NAME_LENGTH) else emptyArray()

@Composable
private fun InvalidSkillDirsGroup(
    dirs: List<InvalidSkillDir>,
    onDelete: (InvalidSkillDir) -> Unit,
) {
    CardGroup(title = { Text(stringResource(R.string.skills_page_invalid_dirs_title)) }) {
        dirs.forEach { dir ->
            item(
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Alert01,
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                },
                headlineContent = {
                    Text(dir.dirName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = { Text(invalidSkillReasonText(dir.reason)) },
                trailingContent = {
                    ItemActionMenu(
                        actions = listOf(
                            ItemAction(
                                text = stringResource(R.string.delete),
                                icon = HugeIcons.Delete01,
                                destructive = true,
                                onClick = { onDelete(dir) },
                            ),
                        )
                    )
                },
            )
        }
    }
}

@Composable
private fun SkillCard(
    skill: SkillMetadata,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = if (skill.builtin) 16.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CardGroupIcon(HugeIcons.Puzzle)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = skill.name,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (skill.builtin) {
                        Tag { Text(stringResource(R.string.skills_page_builtin_tag)) }
                    }
                }
                Text(
                    text = skill.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!skill.compatibility.isNullOrBlank()) {
                    Text(
                        text = skill.compatibility,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            // 内置技能只读，不提供删除
            if (!skill.builtin) {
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
}

private const val SKILL_SHEET_PAGE_SOURCE = 0
private const val SKILL_SHEET_PAGE_MANUAL = 1
private const val SKILL_SHEET_PAGE_GITHUB = 2

@Composable
internal fun SkillImportSheet(
    submission: SkillSubmission,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    onImportFromFile: () -> Unit,
) {
    var currentPage by rememberSaveable { mutableIntStateOf(SKILL_SHEET_PAGE_SOURCE) }
    var manualContent by rememberSaveable { mutableStateOf("") }
    var githubUrl by rememberSaveable { mutableStateOf("") }
    val submitting = submission.busy
    var manualError by rememberSaveable { mutableStateOf<String?>(null) }
    var githubError by rememberSaveable { mutableStateOf<String?>(null) }
    val result = submission.result
    LifecycleResumeEffect(submission, result) {
        if (result != null && submission.consume(result)) {
            result.message?.let(onMessage)
            when {
                result.success -> onDismiss()
                currentPage == SKILL_SHEET_PAGE_MANUAL -> manualError = result.message
                else -> githubError = result.message
            }
        }
        onPauseOrDispose {}
    }

    val sourceScrollState = rememberScrollState()
    val manualScrollState = rememberScrollState()
    val githubScrollState = rememberScrollState()

    // 保存任务由 ViewModel 持有，关闭面板不会中止写入。
    val handleDismiss = { if (!submission.busy) onDismiss() }
    val handleBackToSource = {
        if (!submission.busy) currentPage = SKILL_SHEET_PAGE_SOURCE
    }

    EditorSheet(
        page = currentPage,
        onDismiss = handleDismiss,
        dismissEnabled = !submitting,
        onBack = if (currentPage != SKILL_SHEET_PAGE_SOURCE) handleBackToSource else null,
        hasUnsavedChanges = when (currentPage) {
            SKILL_SHEET_PAGE_MANUAL -> manualContent.isNotEmpty()
            SKILL_SHEET_PAGE_GITHUB -> githubUrl.isNotEmpty()
            else -> false
        },
    ) { targetPage ->
        when (targetPage) {
            SKILL_SHEET_PAGE_SOURCE -> {
                SkillImportSourcePage(
                    scrollState = sourceScrollState,
                    onCancel = {
                        if (currentPage == SKILL_SHEET_PAGE_SOURCE) handleDismiss()
                    },
                    onAddManually = {
                        if (currentPage != SKILL_SHEET_PAGE_SOURCE) return@SkillImportSourcePage
                        manualContent = ""
                        manualError = null
                        currentPage = SKILL_SHEET_PAGE_MANUAL
                    },
                    onImportFromFile = {
                        if (currentPage == SKILL_SHEET_PAGE_SOURCE) onImportFromFile()
                    },
                    onImportFromGitHub = {
                        if (currentPage != SKILL_SHEET_PAGE_SOURCE) return@SkillImportSourcePage
                        githubUrl = ""
                        githubError = null
                        currentPage = SKILL_SHEET_PAGE_GITHUB
                    },
                )
            }

            SKILL_SHEET_PAGE_MANUAL -> {
                AddSkillPage(
                    content = manualContent,
                    onContentChange = {
                        manualContent = it
                        if (manualError != null) manualError = null
                    },
                    submitting = submitting,
                    submitError = manualError,
                    scrollState = manualScrollState,
                    onBack = handleBackToSource,
                    onConfirm = { name ->
                        if (submitting || currentPage != SKILL_SHEET_PAGE_MANUAL) return@AddSkillPage
                        manualError = null
                        submission.saveManual(name, manualContent)
                    },
                )
            }

            else -> {
                ImportSkillPage(
                    url = githubUrl,
                    onUrlChange = {
                        githubUrl = it
                        if (githubError != null) githubError = null
                    },
                    submitting = submitting,
                    submitError = githubError,
                    scrollState = githubScrollState,
                    onBack = handleBackToSource,
                    onConfirm = {
                        if (submitting || currentPage != SKILL_SHEET_PAGE_GITHUB || githubUrl.isBlank()) {
                            return@ImportSkillPage
                        }
                        githubError = null
                        submission.importGitHub(githubUrl)
                    },
                )
            }
        }
    }
}

@Composable
private fun SkillImportSourcePage(
    scrollState: ScrollState,
    onCancel: () -> Unit,
    onAddManually: () -> Unit,
    onImportFromFile: () -> Unit,
    onImportFromGitHub: () -> Unit,
) {
    EditorPage(
        title = stringResource(R.string.skills_page_add_title),
        onCancel = onCancel,
        onConfirm = null,
        cancelText = stringResource(R.string.cancel),
        isChild = false,
        scrollState = scrollState,
    ) {
        CardGroup {
            item(
                onClick = onAddManually,
                headlineContent = { Text(stringResource(R.string.skills_page_add_manually)) },
                supportingContent = { Text(stringResource(R.string.skills_page_paste_hint)) },
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Add01,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector = HugeIcons.ArrowRight01,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            item(
                onClick = onImportFromFile,
                headlineContent = { Text(stringResource(R.string.skills_page_import_from_file)) },
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.FileImport,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                },
            )
            item(
                onClick = onImportFromGitHub,
                headlineContent = { Text(stringResource(R.string.skills_page_import_from_github)) },
                supportingContent = { Text(stringResource(R.string.skills_page_repo_url_hint)) },
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Download01,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector = HugeIcons.ArrowRight01,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
    }
}

@Composable
private fun AddSkillPage(
    content: String,
    onContentChange: (String) -> Unit,
    submitting: Boolean,
    submitError: String?,
    scrollState: ScrollState,
    onBack: () -> Unit,
    onConfirm: (name: String) -> Unit,
) {
    val validation = remember(content) { SkillValidator.validate(content) }
    val name = validation.getOrNull()
    val nameError = content.isNotBlank() && name == null
    val validationError = (validation.exceptionOrNull() as? SkillValidationException)?.error

    EditorPage(
        title = stringResource(R.string.skills_page_add_manually),
        subtitle = name?.let { stringResource(R.string.skills_page_skill_name, it) },
        onCancel = onBack,
        onConfirm = { name?.let(onConfirm) },
        confirmEnabled = name != null && !submitting,
        cancelEnabled = !submitting,
        confirmText = stringResource(R.string.skills_page_save),
        cancelText = stringResource(R.string.cancel),
        isChild = true,
        scrollState = scrollState,
    ) {
        OutlinedTextField(
            value = content,
            onValueChange = onContentChange,
            enabled = !submitting,
            label = { Text(stringResource(R.string.skills_page_skill_content_label)) },
            placeholder = {
                Text(
                    "---\nname: my-skill\ndescription: \"...\"\n---\n\n" +
                        stringResource(R.string.skills_page_skill_body_placeholder),
                    fontFamily = FontFamily.Monospace,
                )
            },
            supportingText = {
                when {
                    nameError -> Text(
                        validationError?.let { stringResource(it.messageRes, *it.formatArgs) }.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                    )

                    name != null -> Text(stringResource(R.string.skills_page_skill_name, name))
                    else -> Text(stringResource(R.string.skills_page_paste_hint))
                }
            },
            isError = nameError,
            minLines = 10,
            shape = MaterialTheme.shapes.medium,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )

        if (submitError != null) {
            SkillSheetErrorBanner(message = submitError)
        }
    }
}

@Composable
private fun ImportSkillPage(
    url: String,
    onUrlChange: (String) -> Unit,
    submitting: Boolean,
    submitError: String?,
    scrollState: ScrollState,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    EditorPage(
        title = stringResource(R.string.skills_page_import_from_github),
        onCancel = onBack,
        onConfirm = onConfirm,
        confirmEnabled = url.isNotBlank() && !submitting,
        cancelEnabled = !submitting,
        confirmText = stringResource(R.string.skills_page_import_confirm),
        cancelText = stringResource(R.string.cancel),
        isChild = true,
        scrollState = scrollState,
    ) {
        val confirm = LocalEditorPageConfirm.current
        Text(
            text = stringResource(R.string.skills_page_import_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = url,
            onValueChange = onUrlChange,
            label = { Text(stringResource(R.string.skills_page_repo_url_label)) },
            placeholder = { Text("https://github.com/owner/repo", fontFamily = FontFamily.Monospace) },
            supportingText = { Text(stringResource(R.string.skills_page_repo_url_hint)) },
            singleLine = true,
            enabled = !submitting,
            isError = submitError != null,
            shape = MaterialTheme.shapes.medium,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { confirm() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (submitting) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularWavyProgressIndicator(modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.skills_page_downloading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (submitError != null) {
            SkillSheetErrorBanner(message = submitError)
        }
    }
}

@Composable
private fun SkillSheetErrorBanner(message: String) {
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
