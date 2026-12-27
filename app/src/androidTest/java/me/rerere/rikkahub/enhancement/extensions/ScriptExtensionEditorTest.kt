package me.rerere.rikkahub.enhancement.extensions

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.ExportAction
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
