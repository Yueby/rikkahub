package me.rerere.rikkahub.enhancement.extensions

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.ExportAction
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.rememberToasterState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ScriptExtensionEditorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val folder = TemporaryFolder()

    private val manifest = ExtensionManifest(id = "editor-test", name = "Saved")

    @Test
    fun freshEditorRestoresBothBaselinesAndPendingDocumentWithoutExportingDrafts() {
        val root = folder.newFolder()
        val repository = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
        val saved = runBlocking { repository.createExtension(manifest, "const saved = 1;") }
        val owner = Picker()
        val restoration = StateRestorationTester(compose)
        lateinit var editor: ScriptExtensionEditor
        lateinit var controller: ScriptExtensionExportController
        restoration.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides owner,
                LocalToaster provides rememberToasterState(),
            ) {
                // Force a new ViewModel too, as after process death.
                val token = rememberSaveable { UUID.randomUUID().toString() }
                editor = remember { ScriptExtensionEditor(root, manifest.id, token) }
                controller = rememberScriptExtensionExportController(manifest.id, repository, editor, false)
                LaunchedEffect(editor) { editor.load(repository.listInstalled().single()) }
            }
        }
        compose.waitUntil(5_000) { editor.edits != null }
        val original = editor
        val draftSource = "//" + "d".repeat(MAX_ENTRY_BYTES - 2)
        compose.runOnIdle {
            val edits = requireNotNull(editor.edits)
            edits.basic.value = edits.basic.value.copy(name = "Draft")
            edits.source.value = draftSource
            controller.save(saved, ExtensionExportFormat.JS) {}
            controller.save(saved, ExtensionExportFormat.JS) { error("Duplicate launch") }
        }
        compose.waitUntil(5_000) { owner.launches == 1 }
        val updated = runBlocking {
            repository.upsertExtension(manifest.copy(name = "External"), "const saved = 2;")
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { editor !== original && editor.edits != null }
        val destination = folder.newFile()
        compose.runOnIdle {
            assertNotSame(original, editor)
            assertTrue(controller.isBusy)
            val edits = requireNotNull(editor.edits)
            assertEquals("Draft", edits.basic.value.name)
            assertEquals("Saved", edits.basicBaseline.value.name)
            assertEquals(draftSource, edits.source.value)
            assertEquals(saved.scriptSource, edits.sourceBaseline.value)
            assertTrue(
                runCatching { edits.basic.value.mergeInto(updated.manifest, edits.basicBaseline.value) }.isFailure
            )
            owner.deliver(Uri.fromFile(destination))
        }
        compose.waitUntil(5_000) { !controller.isBusy }
        assertTrue(exportExtensionBytes(saved, ExtensionExportFormat.JS).contentEquals(destination.readBytes()))
        assertFalse(editor.exportFile(ExtensionExportFormat.JS).exists())
        val conflict = runCatching {
            runBlocking {
                val edits = requireNotNull(editor.edits)
                repository.updateSource(manifest.id, edits.source.value, edits.sourceBaseline.value)
            }
        }
        assertTrue(conflict.exceptionOrNull() is IllegalArgumentException)
        assertEquals(updated, runBlocking { repository.listInstalled().single() })
    }

    @Test
    fun exportSheetOffersCancelDuringPreparationOnly() {
        val action = mutableStateOf<ExportAction?>(ExportAction.SAVE)
        var cancellations = 0
        val controller = ScriptExtensionExportController(
            onRequestSave = { _, _, _ -> error("Unexpected save") },
            onRequestShare = { _, _, _ -> error("Unexpected share") },
            onCancelPreparation = {
                cancellations++
                action.value = null
            },
            isBusyProvider = { true },
            activeActionProvider = { action.value },
        )
        compose.setContent {
            ScriptExtensionExportSheet(
                extension = InstalledExtension(manifest, true, "source", 1L),
                hasUnsavedBasicInfo = false,
                hasUnsavedCode = false,
                controller = controller,
                onDismiss = { error("The format selection should stay open") },
            )
        }
        val cancel = compose.onNodeWithText(compose.activity.getString(R.string.cancel))
        cancel.performClick()
        cancel.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, cancellations) }
    }

    @Test
    fun oversizedSavedScriptNeverLaunchesPickerAndZipCancellationUnlocks() {
        val repository = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
        val saved = runBlocking { repository.createExtension(manifest, "//" + "x".repeat(MAX_ENTRY_BYTES - 2)) }
        val editor = ScriptExtensionEditor(folder.newFolder(), manifest.id, UUID.randomUUID().toString())
        val owner = Picker()
        lateinit var controller: ScriptExtensionExportController
        compose.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides owner,
                LocalToaster provides rememberToasterState(),
            ) {
                controller = rememberScriptExtensionExportController(manifest.id, repository, editor, false)
            }
        }
        compose.runOnIdle {
            controller.save(saved.copy(scriptSource = "small"), ExtensionExportFormat.JS) {}
            assertTrue(controller.isBusy)
        }
        compose.waitUntil(5_000) { !controller.isBusy || owner.launches > 0 }
        compose.runOnIdle {
            assertEquals(0, owner.launches)
            assertFalse(controller.isBusy)
            controller.save(saved, ExtensionExportFormat.ZIP) { error("Cancelled preparation launched") }
            controller.cancelPreparation()
        }
        compose.waitUntil(5_000) { !controller.isBusy }
        compose.runOnIdle {
            assertEquals(0, owner.launches)
            controller.save(saved, ExtensionExportFormat.ZIP) {}
        }
        compose.waitUntil(5_000) { owner.launches == 1 }
        compose.runOnIdle { owner.deliver(null) }
        compose.waitUntil(5_000) { !controller.isBusy }
        assertFalse(editor.exportFile(ExtensionExportFormat.ZIP).exists())
    }

    @Test
    fun restoredDraftIsBoundToSessionExtensionAndInstallation() = runBlocking {
        val root = folder.newFolder()
        val token = UUID.randomUUID().toString()
        val original = InstalledExtension(manifest, true, "original", 1L)
        val editor = ScriptExtensionEditor(root, manifest.id, token)
        editor.load(original)
        requireNotNull(editor.edits).source.value = "draft"
        editor.checkpoint()

        suspend fun restoredSource(extension: InstalledExtension, session: String = token): String {
            val other = ScriptExtensionEditor(root, extension.manifest.id, session)
            other.load(extension)
            return requireNotNull(other.edits).source.value
        }
        assertEquals("draft", restoredSource(original))
        assertEquals("original", restoredSource(original.copy(manifest = manifest.copy(id = "other-test"))))
        assertEquals("original", restoredSource(original.copy(installedAt = 2L)))
        assertEquals("original", restoredSource(original, UUID.randomUUID().toString()))
        requireNotNull(editor.edits).source.value = original.scriptSource
        editor.checkpoint()
        assertEquals("original", restoredSource(original))
    }

    @Test
    fun multiFileDraftPersistsAcrossRestoreAndIsBoundToInstallationId() = runBlocking {
        val root = folder.newFolder()
        val token = UUID.randomUUID().toString()
        val project = InstalledExtension(
            manifest = ExtensionManifest(
                id = "multi-draft",
                name = "Multi",
                entry = "main.js",
                moduleMode = ExtensionModuleMode.ESM,
            ),
            enabled = true,
            scriptSource = "export const a = 1;",
            installedAt = 10L,
            files = mapOf("src/util.js" to "export const b = 2;"),
            directories = setOf("empty"),
            installationId = "install-a",
        )
        val editor = ScriptExtensionEditor(root, project.manifest.id, token)
        editor.load(project)
        val edits = requireNotNull(editor.edits)
        edits.workspace.value = edits.workspace.value
            .writeFile("main.js", "export const a = 10;")
            .writeFile("src/util.js", "export const b = 20;")
            .createFile("data/info.json", "{}")
            .createDirectory("assets")
        edits.selectedFilePath.value = "src/util.js"
        edits.currentDirectory.value = "src"
        editor.checkpoint()

        val restored = ScriptExtensionEditor(root, project.manifest.id, token)
        restored.load(project)
        val restoredEdits = requireNotNull(restored.edits)
        assertEquals("export const a = 10;", restoredEdits.workspace.value.readFile("main.js"))
        assertEquals("export const b = 20;", restoredEdits.workspace.value.readFile("src/util.js"))
        assertEquals("{}", restoredEdits.workspace.value.readFile("data/info.json"))
        assertTrue("assets" in restoredEdits.workspace.value.directories)
        assertEquals("src/util.js", restoredEdits.selectedFilePath.value)
        assertEquals("src", restoredEdits.currentDirectory.value)
        assertEquals(project.revision, restoredEdits.baselineRevision.value)

        // Same installedAt but different installationId must not restore old draft.
        val reinstalled = ScriptExtensionEditor(root, project.manifest.id, token)
        reinstalled.load(project.copy(installationId = "install-b"))
        assertEquals("export const a = 1;", requireNotNull(reinstalled.edits).workspace.value.readFile("main.js"))
    }

    @Test
    fun exportSheetHidesJsOptionWhenProjectRequiresZip() {
        var exportedFormat: ExtensionExportFormat? = null
        val controller = ScriptExtensionExportController(
            onRequestSave = { _, format, _ -> exportedFormat = format },
            onRequestShare = { _, _, _ -> },
            onCancelPreparation = {},
            isBusyProvider = { false },
            activeActionProvider = { null },
        )
        val zipOnlyProject = InstalledExtension(
            manifest = ExtensionManifest(id = "zip-only", name = "多文件项目", moduleMode = ExtensionModuleMode.ESM),
            enabled = true,
            scriptSource = "export const x = 1;",
            installedAt = 1L,
            files = mapOf("src/extra.js" to "export const y = 2;"),
        )
        assertTrue(zipOnlyProject.requiresZip)
        compose.setContent {
            ScriptExtensionExportSheet(
                extension = zipOnlyProject,
                hasUnsavedBasicInfo = false,
                hasUnsavedCode = false,
                controller = controller,
                onDismiss = {},
            )
        }
        compose.onNodeWithText(compose.activity.getString(R.string.ex_ext_export_format_js)).assertDoesNotExist()
        compose.onNodeWithText("zip-only.zip").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.export_save_file)).performClick()
        compose.runOnIdle { assertEquals(ExtensionExportFormat.ZIP, exportedFormat) }
    }

    @Test
    fun assistantExtensionListExcludesLibraries() {
        val script = InstalledExtension(
            manifest = ExtensionManifest(id = "my-script", name = "可见脚本", kind = ExtensionKind.SCRIPT),
            enabled = true,
            scriptSource = "const x = 1;",
            installedAt = 1L,
        )
        val library = InstalledExtension(
            manifest = ExtensionManifest(
                id = "my-lib",
                name = "隐藏公共库",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            enabled = false,
            scriptSource = "export const y = 2;",
            installedAt = 2L,
        )
        compose.setContent {
            ScriptExtensionsContent(
                extensions = listOf(script, library),
                selectedIds = emptySet(),
                onToggle = { _, _ -> },
            )
        }
        compose.onNodeWithText("可见脚本").assertIsDisplayed()
        compose.onNodeWithText("隐藏公共库").assertDoesNotExist()
    }

    @Test
    fun importReviewRejectsUnconfirmedPermissionExpansion() {
        val current = InstalledExtension(
            manifest = ExtensionManifest(id = "perm-ext", name = "权限测试", version = "1.0.0"),
            enabled = true,
            scriptSource = "const a = 1;",
            installedAt = 1L,
        )
        val incoming = InstalledExtension(
            manifest = ExtensionManifest(
                id = "perm-ext",
                name = "权限测试",
                version = "1.1.0",
                permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("api.example.org")),
            ),
            enabled = false,
            scriptSource = "const a = 2;",
            installedAt = 0L,
        )
        var confirmedDigest: String? = null
        compose.setContent {
            ExtensionImportReviewSheet(
                summary = buildExtensionReviewSummary(incoming, current),
                busy = false,
                errorMessage = null,
                onDismiss = {},
                onConfirm = { confirmedDigest = it },
            )
        }
        compose.onNodeWithText("确认更新").assertIsNotEnabled()
        compose.onNodeWithText("我已核对权限与依赖摘要").performScrollTo().performClick()
        compose.onNodeWithText("确认更新").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(incoming.contentDigest, confirmedDigest) }
    }

    @Test
    fun libraryLockReviewRequiresExplicitAckAndPassesReviewedDigest() {
        val host = InstalledExtension(
            manifest = ExtensionManifest(
                id = "host-one",
                name = "宿主",
                moduleMode = ExtensionModuleMode.ESM,
                permissions = ExtensionPermissions(kv = true),
            ),
            enabled = true,
            scriptSource = "export const x = 1;",
            installedAt = 1L,
        )
        val lib = InstalledExtension(
            manifest = ExtensionManifest(
                id = "util-one",
                name = "公共工具库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            enabled = false,
            scriptSource = (1..201).joinToString("\n") { "export const line$it = $it;" },
            installedAt = 2L,
        )
        var lockedDigest: String? = null
        compose.setContent {
            LibraryLockReviewSheet(
                host = host,
                review = buildLibrarySnapshotReview(null, lib),
                busy = false,
                errorMessage = null,
                onDismiss = {},
                onConfirm = { lockedDigest = it },
            )
        }
        compose.onNodeWithText("确认锁定快照").assertIsNotEnabled()
        compose.onNodeWithText("全部源码").performScrollTo().performClick()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        compose.onNodeWithText("下一页").performClick()
        compose.onNodeWithText("export const line201 = 201;", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.back)).performClick()
        compose.onNodeWithText("确认锁定快照").assertIsNotEnabled()
        compose.onNodeWithText("我已核对库摘要与代码差异").performScrollTo().performClick()
        compose.onNodeWithText("确认锁定快照").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(lib.contentDigest, lockedDigest) }
    }

    @Test
    fun codeTabFileTreeUsesCompactPathBarWithoutRedundantEditCodeButton() {
        val project = InstalledExtension(
            manifest = ExtensionManifest(
                id = "ui-tree-test",
                name = "UI 测试",
                entry = "main.js",
                moduleMode = ExtensionModuleMode.ESM,
            ),
            enabled = true,
            scriptSource = "export const main = 1;",
            installedAt = 1L,
            files = mapOf("src/utils/helper.js" to "export const helper = 2;"),
        )
        val initialWorkspace = ProjectWorkspaceDraft.fromExtension(project)
        var currentSelectedFile = "main.js"
        compose.setContent {
            CompositionLocalProvider(LocalToaster provides rememberToasterState()) {
                var workspace by remember { mutableStateOf(initialWorkspace) }
                var selectedFile by remember { mutableStateOf("main.js") }
                var currentDirectory by remember { mutableStateOf("") }
                ExtensionProjectCodeTab(
                    extension = project,
                    workspace = workspace,
                    baseline = initialWorkspace,
                    selectedFilePath = selectedFile,
                    currentDirectory = currentDirectory,
                    errorMessage = null,
                    hasConflict = false,
                    busy = false,
                    libraryUpdateCount = 0,
                    onWorkspaceChange = { workspace = it },
                    onSelectFile = {
                        selectedFile = it
                        currentSelectedFile = it
                    },
                    onDirectoryChange = { currentDirectory = it },
                    onRestore = {},
                    onReloadLatest = {},
                    onSave = {},
                    onOpenLibrariesSheet = {},
                    isActive = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Open file tree from toolbar
        compose.onNodeWithContentDescription("项目文件树").assertIsDisplayed().performClick()
        compose.onNodeWithText("编辑代码").assertDoesNotExist()
        compose.onNodeWithText("/").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回上级目录").assertIsNotEnabled()
        compose.onNodeWithContentDescription("新建文件").assertIsEnabled()
        compose.onNodeWithContentDescription("新建空目录").assertIsEnabled()

        // Navigate into src/utils and open helper.js directly into code editor
        compose.onNodeWithText("src").performClick()
        compose.onNodeWithText("/src").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回上级目录").assertIsEnabled()
        compose.onNodeWithText("utils").performClick()
        compose.onNodeWithText("/src/utils").assertIsDisplayed()
        compose.onNodeWithText("helper.js").performClick()

        compose.runOnIdle { assertEquals("src/utils/helper.js", currentSelectedFile) }
        compose.onNodeWithContentDescription("项目文件树").assertIsDisplayed()
    }

    @Test
    fun detailPagerTabsReflectLibraryAndScriptTabs() {
        val libraryTabs = availableExtensionDetailTabs(isLibrary = true)
        compose.setContent {
            val pagerState = rememberPagerState(pageCount = { libraryTabs.size })
            Column(modifier = Modifier.fillMaxSize()) {
                PagerTabs(pagerState = pagerState, tabs = libraryTabs)
                HorizontalPager(state = pagerState, modifier = Modifier.weight(1f)) { page ->
                    Text(resolveExtensionDetailTab(libraryTabs, page).name)
                }
            }
        }

        compose.onNodeWithText(compose.activity.getString(R.string.ex_ext_basic_info)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.ex_ext_code)).assertIsDisplayed().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.ex_ext_kv_data)).assertDoesNotExist()
        compose.onNodeWithText(ExtensionDetailTab.CODE.name).assertIsDisplayed()
    }

    private class Picker : ActivityResultRegistryOwner {
        @Volatile var launches = 0
        private var code = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                code = requestCode
                launches++
            }
        }

        fun deliver(uri: Uri?) {
            assertTrue(activityResultRegistry.dispatchResult(code, uri))
        }
    }
}
