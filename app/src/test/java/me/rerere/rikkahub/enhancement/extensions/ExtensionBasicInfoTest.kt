package me.rerere.rikkahub.enhancement.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionBasicInfoTest {
    private val original = ExtensionManifest(
        id = "example",
        name = "Original",
        permissions = ExtensionPermissions(
            kv = true,
            allowedDomains = listOf("example.org"),
            allowedImageDomains = listOf("cdn.example.org"),
            allowBackgroundHttp = false,
        ),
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

    @Test
    fun mergesImageDomainsAndBackgroundHttpAndDetectsConflicts() {
        val edited = baseline.copy(
            allowedImageDomainsText = "cdn.example.org, *.hdslb.com",
            allowBackgroundHttp = true,
        ).mergeInto(original, baseline)
        assertEquals(listOf("cdn.example.org", "*.hdslb.com"), edited.permissions.allowedImageDomains)
        assertTrue(edited.permissions.allowBackgroundHttp)

        val externalImageChange = original.copy(
            permissions = original.permissions.copy(allowedImageDomains = listOf("img.other.org")),
        )
        assertThrows(IllegalStateException::class.java) {
            baseline.copy(allowedImageDomainsText = "*.hdslb.com").mergeInto(externalImageChange, baseline)
        }

        val externalBgChange = original.copy(
            permissions = original.permissions.copy(allowBackgroundHttp = true),
        )
        assertEquals(
            externalBgChange,
            baseline.copy(allowBackgroundHttp = true).mergeInto(externalBgChange, baseline),
        )
    }

    @Test
    fun validatesImageDomainPatternsUsingBackendRules() {
        assertTrue(isValidAllowedImageDomain("cdn.example.com"))
        assertTrue(isValidAllowedImageDomain("*.hdslb.com"))
        assertFalse(isValidAllowedImageDomain("*.com"))
        assertFalse(isValidAllowedImageDomain("localhost"))
        assertFalse(isValidAllowedImageDomain("127.0.0.1"))
        assertFalse(isValidAllowedImageDomain("foo.home.arpa"))
        assertFalse(isValidAllowedImageDomain("https://cdn.example.com"))
    }
}
