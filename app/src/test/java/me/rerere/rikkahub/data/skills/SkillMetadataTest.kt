package me.rerere.rikkahub.data.skills

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkillMetadataTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parses boolean and case insensitive string flags`() {
        assertTrue(parseFlag("disable-model-invocation: true"))
        assertTrue(parseFlag("disable-model-invocation: 'tRuE'"))
        assertTrue(parseFlag("disable-model-invocation: tRuE"))
    }

    @Test
    fun `missing false or invalid flags leave model invocation enabled`() {
        assertFalse(parseFlag(""))
        assertFalse(parseFlag("disable-model-invocation: false"))
        assertFalse(parseFlag("disable-model-invocation: 'anything else'"))
        assertFalse(parseFlag("disable-model-invocation: 1"))
    }

    private fun parseFlag(flag: String): Boolean {
        val dir = tempFolder.newFolder()
        dir.resolve("SKILL.md").writeText("---\nname: example\ndescription: Example skill\n$flag\n---\nBody")
        return parseSkillDir(dir, builtin = false).getOrThrow().disableModelInvocation
    }
}
