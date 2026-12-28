package me.rerere.rikkahub.data.skills

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FileFolders
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

class SkillManager internal constructor(
    private val filesDirProvider: () -> File,
    private val settingsStore: SettingsStore,
    private val extractBuiltinSkills: (File) -> Unit,
    private val skillDirParser: (File, Boolean) -> Result<SkillMetadata> = ::parseSkillDir,
) {
    constructor(
        context: Context,
        settingsStore: SettingsStore,
    ) : this(
        filesDirProvider = { context.filesDir },
        settingsStore = settingsStore,
        extractBuiltinSkills = { targetDir -> BuiltinSkills.extractIfNeeded(context, targetDir) },
    )

    companion object {
        private const val TAG = "SkillManager"
        private const val MAX_TOOL_SKILL_FILE_BYTES = 256 * 1024
        private val TOOL_SKILL_NAME = Regex("[a-z0-9-]{1,64}")
    }

    private data class SkillDirFingerprint(
        val dirName: String,
        val dirLastModified: Long,
        val skillFileExists: Boolean,
        val skillFileLastModified: FileTime?,
        val skillFileSize: Long,
    )

    private data class UserSkillsCache(
        val fingerprint: List<SkillDirFingerprint>,
        val skills: List<SkillMetadata>,
    )

    private val builtinLock = Any()
    private val cacheLock = Any()

    @Volatile
    private var builtinExtracted = false

    private var builtinSkillsCache: List<SkillMetadata>? = null
    private var userSkillsCache: UserSkillsCache? = null
    private var userCacheVersion: Long = 0L

    fun getSkillsDir(): File {
        val dir = filesDirProvider().resolve(FileFolders.SKILLS)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getBuiltinSkillsDir(): File {
        val dir = filesDirProvider().resolve(FileFolders.BUILTIN_SKILLS)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * 确保内置技能已从 assets 解压到 [getBuiltinSkillsDir]，每个进程只检查一次。
     */
    fun ensureBuiltinSkillsExtracted() {
        if (builtinExtracted) return
        synchronized(builtinLock) {
            if (builtinExtracted) return
            runCatching {
                extractBuiltinSkills(getBuiltinSkillsDir())
            }.onFailure {
                Log.w(TAG, "ensureBuiltinSkillsExtracted: Failed to extract builtin skills", it)
            }
            builtinExtracted = true
        }
    }

    /**
     * 列出所有可用技能：用户技能 + 内置技能，同名时用户技能覆盖内置技能。
     */
    fun listSkills(): List<SkillMetadata> = mergeWithBuiltinSkills(
        local = listUserSkills(),
        builtin = listBuiltinSkills(),
    )

    fun findSkill(name: String): SkillMetadata? = listSkills().firstOrNull { it.name == name }

    private fun listBuiltinSkills(): List<SkillMetadata> {
        ensureBuiltinSkillsExtracted()
        synchronized(cacheLock) {
            builtinSkillsCache
        }?.let { return it }

        val parsed = listSkillsIn(getBuiltinSkillsDir(), builtin = true)
        return synchronized(cacheLock) {
            builtinSkillsCache ?: parsed.also { builtinSkillsCache = it }
        }
    }

    private fun listUserSkills(): List<SkillMetadata> {
        val (version, cached) = synchronized(cacheLock) {
            userCacheVersion to userSkillsCache
        }
        val dirs = skillDirsIn(getSkillsDir())
        val fingerprint = fingerprintOf(dirs)
        if (cached != null && cached.fingerprint == fingerprint) {
            return cached.skills
        }

        val parsed = parseSkillDirs(dirs, builtin = false)
        synchronized(cacheLock) {
            if (userCacheVersion == version) {
                userSkillsCache = UserSkillsCache(fingerprint = fingerprint, skills = parsed)
            }
        }
        return parsed
    }

    private fun invalidateUserSkillsCache() {
        synchronized(cacheLock) {
            userSkillsCache = null
            userCacheVersion++
        }
    }

    private fun fingerprintOf(dirs: List<File>): List<SkillDirFingerprint> = dirs
        .sortedBy { it.name }
        .map { dir ->
            val skillFile = dir.resolve("SKILL.md")
            val attrs = runCatching {
                Files.readAttributes(skillFile.toPath(), BasicFileAttributes::class.java)
            }.getOrNull()
            val isFile = attrs?.isRegularFile == true
            SkillDirFingerprint(
                dirName = dir.name,
                dirLastModified = dir.lastModified(),
                skillFileExists = isFile,
                skillFileLastModified = if (isFile) attrs.lastModifiedTime() else null,
                skillFileSize = if (isFile) attrs.size() else -1L,
            )
        }

    private fun listSkillsIn(root: File, builtin: Boolean): List<SkillMetadata> =
        parseSkillDirs(skillDirsIn(root), builtin)

    private fun parseSkillDirs(dirs: List<File>, builtin: Boolean): List<SkillMetadata> =
        dirs.mapNotNull { skillDirParser(it, builtin).getOrNull() }

    /**
     * 列出用户技能目录下无法识别为技能的目录，如空目录、缺少 SKILL.md 或 frontmatter 不完整。
     * 这些目录不会出现在 [listSkills] 中，单独列出来让用户清理。
     */
    fun listInvalidSkillDirs(): List<InvalidSkillDir> = skillDirsIn(getSkillsDir())
        .mapNotNull { dir ->
            val reason = when (val error = parseSkillDir(dir, builtin = false).exceptionOrNull()) {
                null -> return@mapNotNull null
                is InvalidSkillException -> error.reason
                else -> InvalidSkillReason.ReadFailed
            }
            InvalidSkillDir(dirName = dir.name, reason = reason)
        }
        .sortedBy { it.dirName }

    suspend fun deleteInvalidSkillDir(dirName: String): Boolean = withContext(Dispatchers.IO) {
        val dir = SkillPaths.resolveSkillDir(getSkillsDir(), dirName) ?: return@withContext false
        if (!dir.isDirectory) return@withContext false
        // 列表展示期间目录可能已在工作区里补全成有效技能，删除前再确认一次
        if (skillDirParser(dir, false).isSuccess) return@withContext false
        val deleted = dir.deleteRecursively()
        if (deleted) invalidateUserSkillsCache()
        deleted
    }

    // 跳过隐藏目录，如原子写入残留的 .<name>.staging.N.tmp
    private fun skillDirsIn(root: File): List<File> =
        root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty()

    fun saveSkill(name: String, content: String): SkillMetadata? {
        // 通过原子写入(staging + rename)落盘，避免直接 mkdirs 失败时
        // writeText 抛出 FileNotFoundException 导致崩溃
        if (!saveSkillFileBytesAtomically(name, mapOf("SKILL.md" to content.toByteArray()))) {
            return null
        }
        invalidateUserSkillsCache()
        val skillDir = resolveSkillDir(name) ?: return null
        return skillDirParser(skillDir, false).getOrNull()
    }

    suspend fun deleteSkill(skill: SkillMetadata): Boolean = withContext(Dispatchers.IO) {
        if (skill.builtin) return@withContext false
        val name = skill.name
        // 按技能实际所在的目录删除：在工作区里直接创建、复制或改过 name 的技能，
        // 目录名可能和 frontmatter 的 name 不一致，按 name 拼路径会找不到目录
        val skillDir = SkillPaths.resolveSkillDir(getSkillsDir(), skill.skillDir.name) ?: return@withContext false
        // 目录不存在时 deleteRecursively 也返回 true，需提前拦截，避免误清理启用状态
        if (!skillDir.exists()) return@withContext false
        val deleted = skillDir.deleteRecursively()
        if (deleted) invalidateUserSkillsCache()
        // 还有同名技能（被覆盖的内置技能或另一个同名用户技能）会继续生效，保留启用状态
        if (deleted && listSkills().none { it.name == name }) {
            settingsStore.update { settings ->
                settings.copy(
                    assistants = settings.assistants.map { assistant ->
                        if (assistant.enabledSkills.contains(name)) {
                            assistant.copy(enabledSkills = assistant.enabledSkills - name)
                        } else {
                            assistant
                        }
                    }
                )
            }
        }
        deleted
    }

    /**
     * 清理所有助手 enabledSkills 中已不存在于磁盘的技能名。
     *
     * 当用户在 App 外直接删除 /skills/ 目录下的技能时，不会走 [deleteSkill] 的清理逻辑，
     * 导致 enabledSkills 残留"幽灵"技能名，使扩展入口角标计数偏大。
     */
    suspend fun pruneOrphanedEnabledSkills(): List<SkillMetadata> = withContext(Dispatchers.IO) {
        invalidateUserSkillsCache()
        val skills = listSkills()
        val existing = skills.mapTo(HashSet()) { it.name }
        settingsStore.update { settings ->
            var changed = false
            val newAssistants = settings.assistants.map { assistant ->
                val pruned = assistant.enabledSkills.filterTo(LinkedHashSet()) { it in existing }
                if (pruned.size != assistant.enabledSkills.size) {
                    changed = true
                    assistant.copy(enabledSkills = pruned)
                } else {
                    assistant
                }
            }
            if (changed) settings.copy(assistants = newAssistants) else settings
        }
        skills
    }

    /** Writes a tool-provided file and reports whether it created the skill's entry point. */
    internal fun writeSkillFile(skillName: String, relativePath: String, content: String): Boolean {
        require(TOOL_SKILL_NAME.matches(skillName)) {
            "Skill name must be 1–64 lowercase letters, digits, or hyphens"
        }
        val segments = relativePath.split('/')
        require(
            segments.none { it.isBlank() || it == "." || it == ".." } &&
                relativePath.none { it == '\\' || it == ':' || it.isISOControl() }
        ) {
            "path must be a relative file path inside the skill directory"
        }
        require(segments.size == 1 || segments.first() != "SKILL.md") { "SKILL.md must be a file" }
        require(content.isNotBlank()) { "Skill file content must not be blank" }
        require(content.length <= MAX_TOOL_SKILL_FILE_BYTES) { "Skill file exceeds 256 KiB" }
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_TOOL_SKILL_FILE_BYTES) { "Skill file exceeds 256 KiB" }
        if (relativePath == "SKILL.md") {
            require(
                content.lineSequence().first() == "---"
            ) { "SKILL.md must start with a frontmatter delimiter (---)" }
            val frontmatter = SkillFrontmatterParser.parse(content)
            require(frontmatter["name"] == skillName && !frontmatter["description"].isNullOrBlank()) {
                "SKILL.md must have valid frontmatter with name '$skillName' and a non-blank description"
            }
        }

        val root = getSkillsDir()
        require(!Files.isSymbolicLink(root.toPath())) { "Skills directory must not be a symbolic link" }
        val skillDir = SkillPaths.resolveSkillDir(root, skillName)
            ?: error("Skill directory must be inside the user skills directory")
        require(skillDir == root.canonicalFile.resolve(skillName) && !Files.isSymbolicLink(skillDir.toPath())) {
            "Skill directory must be inside the user skills directory"
        }
        if (relativePath != "SKILL.md") {
            val entryFile = skillDir.resolve("SKILL.md")
            require(
                entryFile.isFile &&
                    !Files.isSymbolicLink(entryFile.toPath()) &&
                    SkillValidator.validate(entryFile.readText()).getOrNull() == skillName
            ) {
                "Create a valid SKILL.md for '$skillName' before adding supporting files"
            }
        }
        val target = SkillPaths.resolveSkillFile(skillDir, relativePath)
            ?: error("File must be inside the skill directory")
        require(target == skillDir.resolve(relativePath)) { "File must be inside the skill directory" }
        var component = skillDir
        for (segment in segments) {
            component = component.resolve(segment)
            require(!Files.isSymbolicLink(component.toPath())) { "Skill file paths cannot use symbolic links" }
        }
        val targetPath = target.toPath()
        val created = relativePath == "SKILL.md" && !Files.exists(targetPath)
        val keepExecutable = (Files.exists(targetPath) && target.canExecute()) || content.startsWith("#!")
        val parent = targetPath.parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, ".skill-", ".tmp")
        try {
            Files.write(temp, bytes)
            if (keepExecutable) temp.toFile().setExecutable(true, false)
            Files.move(temp, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            invalidateUserSkillsCache()
        } finally {
            Files.deleteIfExists(temp)
        }
        return created
    }

    fun saveSkillFile(skillName: String, relativePath: String, content: String): Boolean {
        val skillDir = resolveSkillDir(skillName) ?: return false
        val target = SkillPaths.resolveSkillFile(skillDir, relativePath) ?: return false
        val parent = target.parentFile ?: return false
        // 先写同目录临时文件再 rename 覆盖，避免写到一半失败时损坏原文件；
        // IO 异常（如 mkdirs 失败导致 FileNotFoundException）转为返回 false，不向调用方抛出
        val tempFile = parent.resolve(".${target.name}.tmp")
        return try {
            if (!parent.exists() && !parent.mkdirs()) return false
            tempFile.writeText(content)
            tempFile.renameTo(target).also { saved ->
                if (saved) invalidateUserSkillsCache()
            }
        } catch (e: Exception) {
            Log.w(TAG, "saveSkillFile: Failed to save $skillName/$relativePath", e)
            false
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    fun saveSkillFileBytesAtomically(skillName: String, files: Map<String, ByteArray>): Boolean {
        val skillMd = files["SKILL.md"] ?: return false
        // 目录名必须和 SKILL.md 的 name 一致，否则之后按名字找不到目录
        if (SkillValidator.validate(skillMd.toString(Charsets.UTF_8)).getOrNull() != skillName) {
            Log.w(TAG, "saveSkillFilesAtomically: Invalid SKILL.md for $skillName")
            return false
        }
        val skillsDir = getSkillsDir()
        val targetDir = resolveSkillDir(skillName) ?: return false
        val stagingDir = createTempSkillDir(skillsDir, skillName, "staging") ?: return false
        var backupDir: File? = null

        try {
            for ((relativePath, content) in files) {
                val target = SkillPaths.resolveSkillFile(stagingDir, relativePath) ?: return false
                target.parentFile?.mkdirs()
                target.writeBytes(content)
            }

            if (!stagingDir.resolve("SKILL.md").exists()) return false

            if (targetDir.exists()) {
                backupDir = createTempSkillDir(skillsDir, skillName, "backup") ?: return false
                if (!targetDir.renameTo(backupDir)) return false
            }

            if (!stagingDir.renameTo(targetDir)) {
                if (backupDir != null && !targetDir.exists()) {
                    backupDir.renameTo(targetDir)
                }
                return false
            }

            backupDir?.deleteRecursively()
            return true
        } catch (e: Exception) {
            Log.w(TAG, "saveSkillFilesAtomically: Failed to save $skillName", e)
            if (backupDir != null && !targetDir.exists()) {
                backupDir.renameTo(targetDir)
            }
            return false
        } finally {
            invalidateUserSkillsCache()
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
            if (backupDir?.exists() == true && targetDir.exists()) {
                backupDir.deleteRecursively()
            }
        }
    }

    fun deleteSkillFile(skillName: String, relativePath: String): Boolean {
        val skillDir = resolveSkillDir(skillName) ?: return false
        val target = SkillPaths.resolveSkillFile(skillDir, relativePath) ?: return false
        return target.delete().also { deleted ->
            if (deleted) invalidateUserSkillsCache()
        }
    }

    private fun resolveSkillDir(skillName: String): File? {
        return SkillPaths.resolveSkillDir(getSkillsDir(), skillName)
    }

    private fun createTempSkillDir(skillsRoot: File, skillName: String, suffix: String): File? {
        repeat(100) { attempt ->
            val candidate = skillsRoot.resolve(".$skillName.$suffix.$attempt.tmp")
            if (!candidate.exists() && candidate.mkdirs()) {
                return candidate
            }
        }
        return null
    }
}

/** 解析技能目录；无法识别时为 [InvalidSkillException]，读文件失败时为 IO 异常 */
internal fun parseSkillDir(skillDir: File, builtin: Boolean): Result<SkillMetadata> = runCatching {
    val skillFile = skillDir.resolve("SKILL.md")
    if (!skillFile.isFile) throw InvalidSkillException(InvalidSkillReason.MissingSkillMd)
    val frontmatter = SkillFrontmatterParser.parse(skillFile.readText())
    val name = frontmatter["name"]?.takeIf { it.isNotBlank() }
        ?: throw InvalidSkillException(InvalidSkillReason.MissingName)
    val description = frontmatter["description"]?.takeIf { it.isNotBlank() }
        ?: throw InvalidSkillException(InvalidSkillReason.MissingDescription)
    SkillMetadata(
        name = name,
        description = description,
        compatibility = frontmatter["compatibility"],
        skillDir = skillDir,
        builtin = builtin,
        disableModelInvocation = frontmatter.isTrue("disable-model-invocation"),
    )
}

/** 用户技能目录下无法识别为技能的目录 */
data class InvalidSkillDir(
    val dirName: String,
    val reason: InvalidSkillReason,
)

enum class InvalidSkillReason {
    MissingSkillMd,
    MissingName,
    MissingDescription,
    ReadFailed,
}

private class InvalidSkillException(val reason: InvalidSkillReason) : Exception(reason.name)

data class SkillMetadata(
    val name: String,
    val description: String,
    val compatibility: String? = null,
    val skillDir: File,
    /** 内置技能，来自 assets 解压，只读 */
    val builtin: Boolean = false,
    val disableModelInvocation: Boolean = false,
) {
    val skillFile: File get() = skillDir.resolve("SKILL.md")
}
