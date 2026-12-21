package me.rerere.rikkahub.enhancement.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ExtensionBasicInfoTest {
    private val original = ExtensionManifest(
        id = "example",
        name = "Original",
        permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("example.org")),
    )
    private val baseline = BasicInfoDraft.fromManifest(original)

    @Test
    fun editingNameDoesNotRestoreRevokedPermissions() {
        val revoked = original.copy(permissions = ExtensionPermissions())
        val saved = baseline.copy(name = "Renamed").mergeInto(revoked, baseline)
        assertEquals("Renamed", saved.name)
        assertEquals(revoked.permissions, saved.permissions)
    }

    @Test
    fun rejectsConflictingDomainChangesAndAcceptsMatchingChanges() {
        val external = original.copy(permissions = original.permissions.copy(allowedDomains = listOf("other.org")))
        val failure = assertThrows(IllegalStateException::class.java) {
            baseline.copy(allowedDomainsText = "third.org").mergeInto(external, baseline)
        }
        assertEquals("基本信息已被外部更新，请还原后重新编辑", failure.message)
        assertEquals(external, baseline.copy(allowedDomainsText = "other.org").mergeInto(external, baseline))
    }
}
