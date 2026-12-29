package me.rerere.rikkahub.data.skills

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicInteger

class SkillManagerCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `consecutive listSkills and findSkill calls parse SKILL_md only once when unchanged`() = withManager { env ->
        writeSkill(env.builtinDir, "builtin-alpha", "Builtin Alpha")
        writeSkill(env.userDir, "user-alpha", "User Alpha")

        val first = env.manager.listSkills()
        assertEquals(setOf("user-alpha", "builtin-alpha"), first.map { it.name }.toSet())
        assertEquals(1, env.userParseCount.get())
        assertEquals(1, env.builtinParseCount.get())

        val second = env.manager.listSkills()
        assertEquals(first, second)
        assertEquals(1, env.userParseCount.get())
        assertEquals(1, env.builtinParseCount.get())

        assertEquals("User Alpha", env.manager.findSkill("user-alpha")?.description)
        assertEquals("Builtin Alpha", env.manager.findSkill("builtin-alpha")?.description)
        assertNull(env.manager.findSkill("missing"))
        assertEquals(1, env.userParseCount.get())
        assertEquals(1, env.builtinParseCount.get())
    }

    @Test
    fun `user skill overrides builtin skill with same name even when cached`() = withManager { env ->
        writeSkill(env.builtinDir, "shared", "Builtin version")
        writeSkill(env.builtinDir, "only-builtin", "Only builtin")

        val initial = env.manager.listSkills()
        assertEquals("Builtin version", initial.first { it.name == "shared" }.description)
        assertTrue(initial.first { it.name == "shared" }.builtin)
        assertEquals(2, env.builtinParseCount.get())

        assertNotNull(env.manager.saveSkill("shared", skillMarkdown("shared", "User override")))

        val overridden = env.manager.listSkills()
        val shared = overridden.first { it.name == "shared" }
        assertEquals("User override", shared.description)
        assertFalse(shared.builtin)
        assertEquals(listOf("shared", "only-builtin"), overridden.map { it.name })
        // 内置技能只解析一次，用户覆盖不会触发内置技能重解析
        assertEquals(2, env.builtinParseCount.get())

        assertTrue(env.manager.deleteSkill(shared))
        val restored = env.manager.listSkills()
        assertEquals("Builtin version", restored.first { it.name == "shared" }.description)
        assertTrue(restored.first { it.name == "shared" }.builtin)
        assertEquals(2, env.builtinParseCount.get())
    }

    @Test
    fun `all mutation methods invalidate user skills cache`() = withManager { env ->
        // 1. saveSkill
        assertNotNull(env.manager.saveSkill("alpha", skillMarkdown("alpha", "v1")))
        assertEquals("v1", env.manager.listSkills().single().description)
        val parsesAfterFirstList = env.userParseCount.get()

        // 2. saveSkillFile
        assertTrue(env.manager.saveSkillFile("alpha", "SKILL.md", skillMarkdown("alpha", "v2")))
        assertEquals("v2", env.manager.listSkills().single().description)
        assertTrue(env.userParseCount.get() > parsesAfterFirstList)
        val parsesAfterSaveFile = env.userParseCount.get()

        // 3. writeSkillFile
        assertFalse(env.manager.writeSkillFile("alpha", "SKILL.md", skillMarkdown("alpha", "v3")))
        assertEquals("v3", env.manager.listSkills().single().description)
        assertTrue(env.userParseCount.get() > parsesAfterSaveFile)
        val parsesAfterWriteFile = env.userParseCount.get()

        // 4. saveSkillFileBytesAtomically
        assertTrue(
            env.manager.saveSkillFileBytesAtomically(
                "alpha",
                mapOf("SKILL.md" to skillMarkdown("alpha", "v4").toByteArray()),
            )
        )
        assertEquals("v4", env.manager.listSkills().single().description)
        assertTrue(env.userParseCount.get() > parsesAfterWriteFile)
        val parsesAfterAtomicSave = env.userParseCount.get()

        // 5. deleteSkillFile
        assertTrue(env.manager.deleteSkillFile("alpha", "SKILL.md"))
        assertTrue(env.manager.listSkills().isEmpty())
        assertTrue(env.userParseCount.get() > parsesAfterAtomicSave)

        // 6. deleteInvalidSkillDir (alpha 目录现在缺少 SKILL.md，是无效目录；同时保留一个有效技能以验证缓存失效)
        assertNotNull(env.manager.saveSkill("keep", skillMarkdown("keep", "Keep skill")))
        assertEquals(listOf("keep"), env.manager.listSkills().map { it.name })
        assertTrue(env.manager.deleteInvalidSkillDir("alpha"))
        val parsesAfterDeleteInvalid = env.userParseCount.get()
        assertEquals(listOf("keep"), env.manager.listSkills().map { it.name })
        assertTrue(env.userParseCount.get() > parsesAfterDeleteInvalid)

        // 7. deleteSkill
        val created = env.manager.saveSkill("beta", skillMarkdown("beta", "Beta skill"))!!
        assertEquals(setOf("keep", "beta"), env.manager.listSkills().map { it.name }.toSet())
        assertTrue(env.manager.deleteSkill(created))
        assertEquals(listOf("keep"), env.manager.listSkills().map { it.name })

        // 8. pruneOrphanedEnabledSkills
        assertNotNull(env.manager.saveSkill("gamma", skillMarkdown("gamma", "Gamma skill")))
        env.settingsStore.update { settings ->
            val assistant = settings.assistants.firstOrNull() ?: Assistant()
            settings.copy(assistants = listOf(assistant.copy(enabledSkills = setOf("gamma", "ghost"))))
        }
        assertEquals(2, env.manager.listSkills().size)
        val parsesBeforePrune = env.userParseCount.get()
        val remaining = env.manager.pruneOrphanedEnabledSkills()
        assertEquals(setOf("keep", "gamma"), remaining.map { it.name }.toSet())
        assertTrue(env.userParseCount.get() > parsesBeforePrune)
        assertEquals(setOf("gamma"), env.settingsStore.awaitLoaded().assistants.first().enabledSkills)
    }

    @Test
    fun `external file edits additions and deletions refresh user cache via fingerprint`() = withManager { env ->
        val skillFile = writeSkill(env.userDir, "ext-skill", "Initial desc")
        assertEquals("Initial desc", env.manager.listSkills().single().description)
        assertEquals(1, env.userParseCount.get())

        // 外部直接修改 SKILL.md（即便长度相同，修改时间戳也会触发刷新）
        skillFile.writeText(skillMarkdown("ext-skill", "Updated desc"))
        Files.setLastModifiedTime(skillFile.toPath(), FileTime.fromMillis(System.currentTimeMillis() + 5_000))
        assertEquals("Updated desc", env.manager.listSkills().single().description)
        assertEquals(2, env.userParseCount.get())

        // 外部新增目录
        writeSkill(env.userDir, "ext-skill-2", "Second desc")
        assertEquals(setOf("ext-skill", "ext-skill-2"), env.manager.listSkills().map { it.name }.toSet())
        assertEquals(4, env.userParseCount.get())

        // 外部删除目录
        env.userDir.resolve("ext-skill-2").deleteRecursively()
        assertEquals(listOf("ext-skill"), env.manager.listSkills().map { it.name })
        assertEquals(5, env.userParseCount.get())
    }

    @Test
    fun `same size and mtime rewrite refreshes skill metadata`() = withManager { env ->
        val skillFile = writeSkill(env.userDir, "ext-skill", "Initial desc")
        val initial = skillFile.readText().replace(
            "\n---\n",
            "\ndisable-model-invocation: false\n---\n",
        )
        skillFile.writeText(initial)
        assertFalse(env.manager.findSkill("ext-skill")!!.disableModelInvocation)
        val modified = Files.getLastModifiedTime(skillFile.toPath())
        val size = skillFile.length()

        val updated = initial.replace("Initial desc", "Updated desc").replace("false\n", "true \n")
        skillFile.writeText(updated)
        Files.setLastModifiedTime(skillFile.toPath(), modified)
        assertEquals(size, skillFile.length())
        assertEquals(modified, Files.getLastModifiedTime(skillFile.toPath()))

        val refreshed = env.manager.findSkill("ext-skill")!!
        assertEquals("Updated desc", refreshed.description)
        assertTrue(refreshed.disableModelInvocation)
        assertEquals(2, env.userParseCount.get())
    }

    @Test
    fun `body only changes reuse parsed frontmatter`() = withManager { env ->
        val skillFile = writeSkill(env.userDir, "ext-skill", "Initial desc")
        val initial = env.manager.listSkills()

        skillFile.appendText("\nUpdated instructions")

        assertEquals(initial, env.manager.listSkills())
        assertEquals(1, env.userParseCount.get())
    }

    @Test
    fun `microbenchmark compares uncached vs cached listSkills across 50 skills`() = withManager { env ->
        val skillCount = 50
        repeat(skillCount) { i ->
            writeSkill(env.userDir, "bench-skill-$i", "Benchmark skill number $i with metadata description")
        }

        val iterations = 20
        // 预热
        env.manager.listSkills()

        // 模拟未缓存：每次新建 SkillManager 强制从磁盘重新解析全部 50 个 SKILL.md
        val uncachedStartNs = System.nanoTime()
        repeat(iterations) {
            val fresh = SkillManager(
                filesDirProvider = { env.filesDir },
                settingsStore = env.settingsStore,
                extractBuiltinSkills = {},
            )
            assertEquals(skillCount, fresh.listSkills().size)
        }
        val uncachedTotalMs = (System.nanoTime() - uncachedStartNs) / 1_000_000.0

        // 启用缓存：复用同一个 SkillManager 连续调用 listSkills
        val cachedStartNs = System.nanoTime()
        repeat(iterations) {
            assertEquals(skillCount, env.manager.listSkills().size)
        }
        val cachedTotalMs = (System.nanoTime() - cachedStartNs) / 1_000_000.0

        println(
            "SkillManager 50-skill microbenchmark ($iterations iterations): " +
                "uncached=${"%.2f".format(
                    uncachedTotalMs
                )}ms (${"%.2f".format(uncachedTotalMs / iterations)}ms/call), " +
                "cached=${"%.2f".format(cachedTotalMs)}ms (${"%.2f".format(cachedTotalMs / iterations)}ms/call)"
        )
        assertTrue(
            "Expected cached listSkills (${cachedTotalMs}ms) to be faster than uncached (${uncachedTotalMs}ms)",
            cachedTotalMs < uncachedTotalMs,
        )
    }

    private data class TestEnv(
        val filesDir: File,
        val userDir: File,
        val builtinDir: File,
        val settingsStore: SettingsStore,
        val manager: SkillManager,
        val userParseCount: AtomicInteger,
        val builtinParseCount: AtomicInteger,
    )

    private fun withManager(block: suspend (TestEnv) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val filesDir = tempFolder.newFolder()
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                tempFolder.newFile("settings-${System.nanoTime()}.preferences_pb")
            }
            val settingsStore = SettingsStore(dataStore, scope)
            val userParseCount = AtomicInteger(0)
            val builtinParseCount = AtomicInteger(0)
            val manager = SkillManager(
                filesDirProvider = { filesDir },
                settingsStore = settingsStore,
                extractBuiltinSkills = {},
                skillDirParser = { dir, builtin, source ->
                    if (builtin) builtinParseCount.incrementAndGet() else userParseCount.incrementAndGet()
                    parseSkillDir(dir, builtin, source)
                },
            )
            block(
                TestEnv(
                    filesDir = filesDir,
                    userDir = manager.getSkillsDir(),
                    builtinDir = manager.getBuiltinSkillsDir(),
                    settingsStore = settingsStore,
                    manager = manager,
                    userParseCount = userParseCount,
                    builtinParseCount = builtinParseCount,
                )
            )
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun writeSkill(root: File, name: String, description: String): File {
        val dir = root.resolve(name).apply { mkdirs() }
        return dir.resolve("SKILL.md").apply {
            writeText(skillMarkdown(name, description))
        }
    }

    private fun skillMarkdown(name: String, description: String): String =
        """
            ---
            name: $name
            description: $description
            ---
            Instructions for $name
        """.trimIndent()
}
