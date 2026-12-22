package me.rerere.rikkahub.enhancement.settingsagent

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionPermissions
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsSnapshotAndToolsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun snapshotsPruneReloadAndKeepFullSettings() = runBlocking {
        val root = folder.newFolder()
        val snapshots = SettingsSnapshotStore(root)
        val captured = (0..20).map { index ->
            snapshots.capture(Settings(webServerAccessPassword = "secret$index"), "pre_patch", "Edit", listOf("/titlePrompt"))
        }
        assertEquals(captured.drop(1).reversed(), snapshots.snapshotsFlow.value)
        assertNull(snapshots.readSnapshotSettings(captured.first().id))
        val reopened = SettingsSnapshotStore(root)
        assertEquals(captured.last(), reopened.listSnapshots().first())
        assertEquals("secret20", reopened.readSnapshotSettings(captured.last().id)?.second?.webServerAccessPassword)
        assertTrue(reopened.delete(captured.last().id))
        reopened.clear()
        assertTrue(reopened.snapshotsFlow.value.isEmpty())
    }

    @Test
    fun restoresSettingsAndCapturesCurrentSettingsFirst() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val disk = PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("test.preferences_pb") }
            val store = SettingsStore(disk, scope)
            store.update { it.copy(titlePrompt = "original", webServerAccessPassword = "old") }
            val snapshots = SettingsSnapshotStore(folder.newFolder())
            val original = snapshots.capture(store.awaitLoaded(), "pre_patch", "Edit", listOf("/titlePrompt"))
            store.update { it.copy(titlePrompt = "changed", webServerAccessPassword = "new") }
            assertTrue(snapshots.restore(original.id, store) { false }.isFailure)
            assertEquals(listOf(original), snapshots.listSnapshots())
            assertEquals(original, snapshots.restore(original.id, store).getOrThrow())
            assertEquals("original", store.awaitLoaded().titlePrompt)
            val before = snapshots.listSnapshots().first()
            assertEquals("pre_rollback", before.source)
            assertEquals("changed", snapshots.readSnapshotSettings(before.id)?.second?.titlePrompt)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun extensionUpsertValidatesSyntaxAndPreservesMetadata() = runBlocking {
        val repo = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
        val manifest = ExtensionManifest("test-addon", "Test addon", permissions = ExtensionPermissions(
            allowedDomains = listOf("example.org"),
        ))
        assertThrows(IllegalArgumentException::class.java) { checkExtensionPermissions(manifest, false) }
        checkExtensionPermissions(manifest, true)
        val original = repo.upsertExtension(manifest, "const valid = true;", enabled = false)
        assertTrue(runCatching { repo.upsertExtension(manifest, "const = ;") }.isFailure)
        assertEquals(original, repo.listInstalled().single())
        val updated = repo.upsertExtension(manifest.copy(name = "Updated"), "const valid = false;")
        assertEquals(original.installedAt, updated.installedAt)
        assertFalse(updated.enabled)
        assertTrue(repo.upsertExtension(manifest, updated.scriptSource, enabled = true).enabled)
    }

    @Test
    fun protectsBuiltinSkillsAndRejectsTraversal() {
        val root = folder.newFolder()
        assertThrows(IllegalArgumentException::class.java) {
            requireUserSkill(SkillMetadata("builtin", "Builtin", skillDir = root, builtin = true))
        }
        assertEquals(root.resolve("scripts/main.js").canonicalFile, resolveAgentSkillFile(root, "scripts/main.js"))
        for (path in listOf("../outside", "scripts/../SKILL.md", "/outside", "C:/outside", "..\\outside")) {
            assertThrows(IllegalArgumentException::class.java) { resolveAgentSkillFile(root, path) }
        }
    }
}
