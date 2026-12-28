package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class ScriptExtensionProjectUiLogicTest {
    @get:Rule val folder = TemporaryFolder()

    private fun repository() = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))

    @Test
    fun legacyDraftKeepsItsSourceAndDoesNotAdoptAnExternallyChangedRevision() = runBlocking {
        val repo = repository()
        val manifest = ExtensionManifest("legacy-kit", "Legacy")
        val original = repo.createExtension(manifest, "const value = 1;")
        val changed = repo.updateSource(manifest.id, "const value = 2;")
        val draftSource = "const value = 3;"
        val noBackup = folder.newFolder()
        val sessionId = UUID.randomUUID().toString()
        val basic = Json.encodeToJsonElement(BasicInfoDraft.fromManifest(manifest))
        fun writeLegacyDraft(source: String) {
            noBackup.resolve("script-editor/$sessionId.json").apply {
                parentFile!!.mkdirs()
                writeText(buildJsonObject {
                    put("extensionId", manifest.id)
                    put("installedAt", original.installedAt)
                    put("basic", basic)
                    put("basicBaseline", basic)
                    put("source", source)
                    put("sourceBaseline", original.scriptSource)
                }.toString())
            }
        }
        writeLegacyDraft(draftSource)
        val matching = ScriptExtensionEditor(noBackup, manifest.id, sessionId).apply { load(original) }
        assertEquals(original.revision, matching.edits!!.baselineRevision.value)

        val conflicting = ScriptExtensionEditor(noBackup, manifest.id, sessionId).apply { load(changed) }
        val beforeCheckpoint = conflicting.edits!!
        assertTrue(beforeCheckpoint.hasUnsavedWorkspace)
        assertEquals(draftSource, beforeCheckpoint.source.value)
        assertEquals(original.scriptSource, beforeCheckpoint.sourceBaseline.value)
        assertNull(beforeCheckpoint.baselineRevision.value)
        conflicting.checkpoint()

        val reopened = ScriptExtensionEditor(noBackup, manifest.id, sessionId).apply { load(changed) }.edits!!
        assertEquals(draftSource, reopened.source.value)
        assertNull(reopened.baselineRevision.value)
        assertEquals(changed, repo.project(manifest.id))

        writeLegacyDraft(original.scriptSource)
        val unchanged = ScriptExtensionEditor(noBackup, manifest.id, sessionId).apply { load(changed) }.edits!!
        assertFalse(unchanged.hasUnsavedWorkspace)
        assertEquals(changed.scriptSource, unchanged.source.value)
        assertEquals(changed.revision, unchanged.baselineRevision.value)
    }

    @Test
    fun workspaceDraftBrowsesFoldersPreservesEditsAndCommitsAtomicBatch() = runBlocking {
        val repo = repository()
        val initial = repo.createProject(
            ExtensionManifest(
                id = "multi-kit",
                name = "多文件测试",
                entry = "main.js",
                moduleMode = ExtensionModuleMode.CLASSIC,
                capabilities = setOf(ExtensionCapability.RENDER),
            ),
            "function renderMessage({ text }) { return text; }",
        )

        val baseline = ProjectWorkspaceDraft.fromExtension(initial)
        assertEquals(listOf("main.js"), baseline.entriesIn("").map { it.path })

        var draft = baseline
            .setModuleMode(ExtensionModuleMode.ESM, initial.manifest.kind, hasDependencies = false)
            .createDirectory("assets/empty")
            .createFile("src/ticket.js", "export const format = v => '[' + v + ']';")
            .createFile("data/route.json", """{"from":"北站","to":"南站"}""")
            .writeFile(
                "main.js",
                "import { format } from './src/ticket.js';\nexport const renderMessage = ({ text }) => format(text);"
            )

        val rootEntries = draft.entriesIn("", baseline)
        assertEquals(listOf("assets", "data", "src", "main.js"), rootEntries.map { it.path })
        assertTrue(rootEntries.take(3).all { it.isDirectory })
        assertTrue(rootEntries.last().isEntry && rootEntries.last().isModified)

        val srcEntries = draft.entriesIn("src", baseline)
        assertEquals(listOf("src/ticket.js"), srcEntries.map { it.path })
        assertTrue(srcEntries.single().isAdded)

        // Move folder without regex-rewriting imports, then update imports manually in the same batch.
        draft = draft
            .move("src", "lib")
            .writeFile(
                "lib/ticket.js",
                "import route from '../data/route.json' with { type: 'json' };\nexport const format = v => route.from + '->' + route.to + ':' + v;",
            )
            .writeFile(
                "main.js",
                "import { format } from './lib/ticket.js';\nexport const renderMessage = ({ text }) => format(text);",
            )
            .createFile("app.js", "export { renderMessage } from './main.js';")
            .setEntry("app.js")

        // Cannot delete entry file or a directory containing the entry.
        assertThrows(IllegalArgumentException::class.java) { draft.delete("app.js") }

        val saved = repo.mutateProject(initial.manifest.id, initial.revision) {
            draft.applyTo(this, baseline)
        }
        assertEquals(ExtensionModuleMode.ESM, saved.manifest.moduleMode)
        assertEquals("app.js", saved.manifest.entry)
        assertTrue("assets/empty" in saved.directories)
        assertEquals(
            "北站->南站:hi",
            repo.runtime.runRender(saved, "hi", 0, "assistant"),
        )

        // Stale revision produces ExtensionRevisionMismatch without mutating persisted files.
        val conflict = runCatching {
            repo.mutateProject(initial.manifest.id, initial.revision) {
                writeFile("app.js", "export const renderMessage = () => 'stale';")
            }
        }
        assertTrue(conflict.exceptionOrNull() is ExtensionRevisionMismatch)
        assertEquals(saved, repo.project(initial.manifest.id))
    }

    @Test
    fun workspaceDraftApplyHandlesFileDirectoryTypeFlips() = runBlocking {
        val repo = repository()
        val initial = repo.createProject(
            ExtensionManifest(
                id = "flip-kit",
                name = "Flip",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER),
            ),
            "export const renderMessage = ({ text }) => text;",
        ) {
            createFile("slot", "plain")
            createFile("dir/child.txt", "hello")
        }

        val baseline = ProjectWorkspaceDraft.fromExtension(initial)
        val draft = baseline
            .delete("slot")
            .createFile("slot/nested.txt", "now-dir")
            .delete("dir")
            .createFile("dir", "now-file")

        val updated = repo.mutateProject(initial.manifest.id, initial.revision) {
            draft.applyTo(this, baseline)
        }
        assertEquals("now-dir", updated.readFile("slot/nested.txt"))
        assertEquals("now-file", updated.readFile("dir"))
        assertNull(updated.readFile("dir/child.txt"))
    }

    @Test
    fun basicInfoEditViaMutateProjectPreservesFilesDirectoriesAndLockedLibraries() = runBlocking {
        val repo = repository()
        val lib = repo.createProject(
            ExtensionManifest(
                id = "shared-kit",
                name = "共享库",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "export const tag = () => 'TAG';",
        )
        val host = repo.createProject(
            ExtensionManifest(
                id = "host-app",
                name = "宿主脚本",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER),
            ),
            "import { tag } from '@lib/shared-kit';\nimport text from './note.txt' with { type: 'text' };\nexport const renderMessage = () => tag() + ':' + text;",
        ) {
            createFile("note.txt", "extra")
            createDirectory("keep-empty")
            lockLibrary(lib.manifest.id, lib.contentDigest)
        }

        val baselineBasic = BasicInfoDraft.fromManifest(host.manifest)
        val editedBasic = baselineBasic.copy(
            name = "重命名后的宿主",
            allowKv = true,
            allowedDomainsText = "api.example.com",
        )
        val latest = repo.project(host.manifest.id)
        val mergedManifest = editedBasic.mergeInto(latest.manifest, baselineBasic)
        val updated = repo.mutateProject(
            id = latest.manifest.id,
            expectedRevision = latest.revision,
            confirmedPermissions = mergedManifest.permissions,
            confirmedCapabilities = mergedManifest.capabilities,
        ) {
            manifest = mergedManifest
        }

        assertEquals("重命名后的宿主", updated.manifest.name)
        assertTrue(updated.manifest.permissions.kv)
        assertEquals(listOf("api.example.com"), updated.manifest.permissions.allowedDomains)
        assertEquals("extra", updated.readFile("note.txt"))
        assertTrue("keep-empty" in updated.directories)
        assertEquals(host.lockedLibraries, updated.lockedLibraries)
        assertEquals("TAG:extra", repo.runtime.runRender(updated, "", 0, "assistant"))
    }

    @Test
    fun libraryStatusDetectsSameVersionDigestChangeAndReviewDiffsFiles() = runBlocking {
        val repo = repository()
        val libV1 = repo.createProject(
            ExtensionManifest(
                id = "fmt-lib",
                name = "格式库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "export const fmt = s => 'v1:' + s;",
        )
        val host = repo.createProject(
            ExtensionManifest(
                id = "host-ext",
                name = "宿主",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER),
            ),
            "import { fmt } from '@lib/fmt-lib';\nexport const renderMessage = ({ text }) => fmt(text);",
        ) {
            lockLibrary(libV1.manifest.id, libV1.contentDigest)
        }

        // Same version string ("1.0.0"), but different source -> digest changes!
        val libSameVerModified = repo.mutateProject(libV1.manifest.id, libV1.revision) {
            writeFile("main.js", "export const fmt = s => 'v1-patched:' + s;")
            createFile("extra.js", "export const extra = 1;")
        }
        assertEquals("1.0.0", libSameVerModified.manifest.version)
        assertNotEquals(libV1.contentDigest, libSameVerModified.contentDigest)

        // Updating source library must NOT change host's locked snapshot.
        assertEquals("v1:hi", repo.runtime.runRender(repo.project(host.manifest.id), "hi", 0, "assistant"))

        val states = resolveLockedLibraryStates(host, repo.listInstalled())
        val state = states.single()
        assertEquals(LockedLibraryStatus.UPDATE_AVAILABLE, state.status)
        assertTrue(state.sameVersionDigestChanged)

        val review = buildLibrarySnapshotReview(state.locked, libSameVerModified)
        assertTrue(review.isUpgrade)
        assertTrue(review.sameVersionDigestChanged)
        assertEquals(libV1.contentDigest, review.oldDigest)
        assertEquals(libSameVerModified.contentDigest, review.newDigest)
        assertEquals(listOf("extra.js", "main.js"), review.fileDiffs.map { it.path })
        assertEquals(SnapshotFileChangeKind.ADDED, review.fileDiffs[0].kind)
        assertEquals(SnapshotFileChangeKind.MODIFIED, review.fileDiffs[1].kind)

        // Host explicitly upgrades with the reviewed digest.
        val upgradedHost = repo.mutateProject(host.manifest.id, host.revision) {
            lockLibrary(review.libraryId, review.newDigest)
        }
        assertEquals("v1-patched:hi", repo.runtime.runRender(upgradedHost, "hi", 0, "assistant"))
        assertEquals(
            LockedLibraryStatus.UP_TO_DATE,
            resolveLockedLibraryStates(upgradedHost, repo.listInstalled()).single().status,
        )

        // Deleting source library leaves host snapshot valid and marks status SOURCE_MISSING.
        assertEquals(listOf(upgradedHost), repo.dependents(libV1.manifest.id))
        repo.delete(libV1.manifest.id)
        assertEquals(
            LockedLibraryStatus.SOURCE_MISSING,
            resolveLockedLibraryStates(upgradedHost, repo.listInstalled()).single().status,
        )
        assertEquals("v1-patched:hi", repo.runtime.runRender(upgradedHost, "hi", 0, "assistant"))
    }

    @Test
    fun reviewSummaryFlagsPermissionExpansionAndSameVersionLibraryChanges() = runBlocking {
        val repoA = repository()
        val repoB = repository()

        val libA = repoA.createProject(
            ExtensionManifest(
                id = "util-lib",
                name = "工具库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "export const value = () => 'a';",
        )
        val current = repoA.createProject(
            ExtensionManifest(
                id = "app-ext",
                name = "应用",
                version = "1.0.0",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER),
            ),
            "import { value } from '@lib/util-lib';\nexport const renderMessage = () => value();",
        ) {
            lockLibrary(libA.manifest.id, libA.contentDigest)
        }

        val libB = repoB.createProject(
            ExtensionManifest(
                id = "util-lib",
                name = "工具库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "export const value = () => 'b';",
        )
        val incoming = repoB.createProject(
            ExtensionManifest(
                id = "app-ext",
                name = "应用",
                version = "1.0.0",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER, ExtensionCapability.TOOLS),
                permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("api.example.org")),
            ),
            "import { value } from '@lib/util-lib';\nexport const renderMessage = () => value();",
        ) {
            lockLibrary(libB.manifest.id, libB.contentDigest)
        }

        val summary = buildExtensionReviewSummary(preview = incoming, current = current)
        assertTrue(summary.isUpdate)
        assertFalse(summary.isSameContent)
        assertTrue(summary.sameVersionDigestChanged)
        assertTrue(summary.addedKvPermission)
        assertEquals(listOf("api.example.org"), summary.addedDomains)
        assertEquals(setOf(ExtensionCapability.TOOLS), summary.addedCapabilities)
        assertTrue(summary.hasPermissionExpansion)
        assertTrue(summary.hasCapabilityExpansion)
        assertTrue(summary.hasLibraryAdditionsOrUpdates)
        assertTrue(summary.requiresExplicitAck)

        val libEntry = summary.libraryChanges.single()
        assertEquals(ReviewLibraryChangeKind.UPDATED, libEntry.changeKind)
        assertTrue(libEntry.sameVersionDigestChanged)
        assertTrue(libEntry.fileDiffs.isNotEmpty())
    }

    @Test
    fun starterTemplatesForClassicEsmAndLibraryAreValidInQuickJs() = runBlocking {
        val repo = repository()
        val specs = listOf(
            buildStarterProjectSpec(
                id = "classic-demo",
                name = "Classic Demo",
                description = "",
                kind = ExtensionKind.SCRIPT,
                moduleMode = ExtensionModuleMode.CLASSIC,
                capabilities = ExtensionCapability.entries.toSet(),
                enableKv = true,
                includeSampleFiles = false,
            ),
            buildStarterProjectSpec(
                id = "esm-multi",
                name = "ESM Multi",
                description = "",
                kind = ExtensionKind.SCRIPT,
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = ExtensionCapability.entries.toSet(),
                enableKv = true,
                includeSampleFiles = true,
            ),
            buildStarterProjectSpec(
                id = "esm-single",
                name = "ESM Single",
                description = "",
                kind = ExtensionKind.SCRIPT,
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER),
                enableKv = false,
                includeSampleFiles = false,
            ),
            buildStarterProjectSpec(
                id = "lib-multi",
                name = "Lib Multi",
                description = "",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = emptySet(),
                enableKv = false,
                includeSampleFiles = true,
            ),
            buildStarterProjectSpec(
                id = "lib-single",
                name = "Lib Single",
                description = "",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = emptySet(),
                enableKv = false,
                includeSampleFiles = false,
            ),
        )

        for (spec in specs) {
            val created = repo.createProject(spec.manifest, spec.entrySource) {
                for ((path, content) in spec.extraFiles) createFile(path, content)
                for (dir in spec.extraDirectories) createDirectory(dir)
            }
            assertNull(repo.runtime.validateSyntax(created))
        }

        // Verify ESM starter command actually executes with its helper module.
        val esmMulti = repo.project("esm-multi")
        val cmdResult = repo.runtime.runCommand(esmMulti, "hello", "Rikka")
        assertTrue(cmdResult.ok)
        assertEquals("你好，Rikka！", cmdResult.output)

        // Verify public library starter cannot be enabled, and can be locked & imported by a host.
        val libMulti = repo.project("lib-multi")
        assertFalse(libMulti.enabled)
        assertTrue(runCatching { repo.setEnabled(libMulti.manifest.id, true) }.isFailure)

        val host = repo.createProject(
            ExtensionManifest(
                id = "lib-consumer",
                name = "Consumer",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.RENDER),
            ),
            "import { greet, formatLabel } from '@lib/lib-multi';\nexport const renderMessage = ({ text }) => formatLabel(greet(text), 'OK');",
        ) {
            lockLibrary(libMulti.manifest.id, libMulti.contentDigest)
        }
        assertEquals("你好，世界！：OK", repo.runtime.runRender(host, "世界", 0, "assistant"))
    }

    @Test
    fun defaultDiffPreviewIsBoundedWhileFullSourcePaginationReachesEveryLine() {
        val longOld = (1..450).joinToString("\n") { "export const oldLine$it = $it;" }
        val longNew = (1..450).joinToString("\n") { idx ->
            if (idx == 380) "export const newLine380 = 'changed-after-120';" else "export const oldLine$idx = $idx;"
        }

        val addedDiff = computeFileDiffs(emptyMap(), mapOf("main.js" to longNew)).single()
        assertEquals(DEFAULT_DIFF_PREVIEW_LINES, addedDiff.diffLines.size)
        assertTrue(addedDiff.truncated)
        assertEquals(450, addedDiff.newLineCount)
        assertEquals(longNew, addedDiff.newContent)

        val page0 = paginateSourceLines(longNew, pageIndex = 0)
        assertEquals(3, page0.totalPages)
        assertEquals(1, page0.startLine)
        assertEquals(200, page0.endLine)
        assertEquals(450, page0.totalLines)
        assertFalse(page0.hasPrevious)
        assertTrue(page0.hasNext)
        assertEquals("export const oldLine1 = 1;", page0.lines.first().text)

        val page1 = paginateSourceLines(longNew, pageIndex = 1)
        assertEquals(201, page1.startLine)
        assertEquals(400, page1.endLine)
        assertTrue(page1.hasPrevious)
        assertTrue(page1.hasNext)
        assertTrue(page1.lines.any { it.lineNumber == 380 && "changed-after-120" in it.text })

        val page2 = paginateSourceLines(longNew, pageIndex = 99) // clamped to last page
        assertEquals(2, page2.pageIndex)
        assertEquals(401, page2.startLine)
        assertEquals(450, page2.endLine)
        assertFalse(page2.hasNext)
        assertEquals("export const oldLine450 = 450;", page2.lines.last().text)

        // Full diff reaches changes well beyond the old 120-line limit.
        val fullDiff = computeFullDiffLines(longOld, longNew)
        assertFalse(fullDiff.tooLargeForUnifiedDiff)
        assertTrue(fullDiff.lines.any { it.prefix == '+' && "changed-after-120" in it.text })
        val diffPage = paginateDiffLines(fullDiff.lines, pageIndex = 0)
        assertTrue(diffPage.lines.any { it.diffPrefix == '+' && "changed-after-120" in it.text })

        // Long single line with surrogate pairs wraps safely without losing content.
        val emojiUnit = "\uD83D\uDE80abc"
        val ultraLongLine = emojiUnit.repeat(300)
        val wrappedPage = paginateSourceLines(ultraLongLine, pageIndex = 0, maxCharsPerSegment = 100)
        assertTrue(wrappedPage.lines.size > 1)
        assertFalse(wrappedPage.lines.first().isContinuation)
        assertTrue(wrappedPage.lines.drop(1).all { it.isContinuation && it.lineNumber == 1 })
        assertEquals(ultraLongLine, wrappedPage.lines.joinToString("") { it.text })
    }

    @Test
    fun snapshotVerificationMatchesExactDigestAndRejectsTamperedOrMismatchedVersions() = runBlocking {
        val repo = repository()
        val libV1 = repo.createProject(
            ExtensionManifest(
                id = "audit-lib",
                name = "审查库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "export const v = 'v1';",
        ) {
            createFile("src/keep.js", "export const keep = true;")
        }
        val host = repo.createProject(
            ExtensionManifest(
                id = "audit-host",
                name = "审查宿主",
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "import { v } from '@lib/audit-lib'; export const out = v;",
        ) {
            lockLibrary(libV1.manifest.id, libV1.contentDigest)
        }

        val locked = host.lockedLibraries.getValue(libV1.manifest.id)
        val verifiedLocked = verifyLockedLibrarySnapshot(locked)
        assertTrue(verifiedLocked is SnapshotVerificationResult.Verified)

        // Tampering locked snapshot source without matching digest must fail verification.
        val tampered = locked.copy(source = "export const v = 'evil';")
        val tamperedResult = verifyLockedLibrarySnapshot(tampered)
        assertTrue(tamperedResult is SnapshotVerificationResult.Unverified)
        assertEquals(
            SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT,
            (tamperedResult as SnapshotVerificationResult.Unverified).reason,
        )

        // Mutating installed library changes its digest while keeping version "1.0.0".
        val libV1Modified = repo.mutateProject(libV1.manifest.id, libV1.revision) {
            writeFile("main.js", "export const v = 'v1-new';")
        }

        // Build review retains unchanged files alongside diffs and verifies both snapshots.
        val review = buildLibrarySnapshotReview(locked, libV1Modified)
        assertTrue(review.targetSnapshot is SnapshotVerificationResult.Verified)
        assertTrue(review.previousSnapshot is SnapshotVerificationResult.Verified)
        assertEquals(listOf("main.js"), review.fileDiffs.map { it.path })
        assertEquals(listOf("src/keep.js"), review.unchangedPaths)

        // Resolving old digest without host lock must fail with DIGEST_MISMATCH and never return modified version.
        val mismatch = resolveVerifiedLibrarySnapshot(
            libraryId = libV1.manifest.id,
            expectedDigest = libV1.contentDigest,
            expectedVersion = "1.0.0",
            installedLibraries = listOf(libV1Modified),
            hostLockedLibraries = emptyMap(),
        )
        assertTrue(mismatch is SnapshotVerificationResult.Unverified)
        mismatch as SnapshotVerificationResult.Unverified
        assertEquals(SnapshotVerificationFailureReason.DIGEST_MISMATCH, mismatch.reason)
        assertEquals(libV1Modified.contentDigest, mismatch.currentDigest)

        // Invalid digest format is rejected explicitly.
        val invalid = resolveVerifiedLibrarySnapshot(
            libraryId = libV1.manifest.id,
            expectedDigest = "not-a-sha256",
            expectedVersion = "1.0.0",
            installedLibraries = listOf(libV1Modified),
        )
        assertTrue(invalid is SnapshotVerificationResult.Unverified)
        assertEquals(
            SnapshotVerificationFailureReason.INVALID_DIGEST,
            (invalid as SnapshotVerificationResult.Unverified).reason,
        )
    }

    @Test
    fun detailTabsMatchExtensionKindAndResolveSafelyWithinBounds() {
        val libraryTabs = availableExtensionDetailTabs(isLibrary = true)
        assertEquals(listOf(ExtensionDetailTab.BASIC_INFO, ExtensionDetailTab.CODE), libraryTabs)

        val scriptTabs = availableExtensionDetailTabs(isLibrary = false)
        assertEquals(
            listOf(
                ExtensionDetailTab.BASIC_INFO,
                ExtensionDetailTab.CODE,
                ExtensionDetailTab.KV,
                ExtensionDetailTab.LOGS,
            ),
            scriptTabs,
        )

        assertEquals(ExtensionDetailTab.BASIC_INFO, resolveExtensionDetailTab(libraryTabs, -1))
        assertEquals(ExtensionDetailTab.BASIC_INFO, resolveExtensionDetailTab(libraryTabs, 0))
        assertEquals(ExtensionDetailTab.CODE, resolveExtensionDetailTab(libraryTabs, 1))
        assertEquals(ExtensionDetailTab.CODE, resolveExtensionDetailTab(libraryTabs, 3))
        assertEquals(ExtensionDetailTab.BASIC_INFO, resolveExtensionDetailTab(emptyList(), 2))
    }

    @Test
    fun formatProjectDirectoryPathUsesSlashRootAndPrefixedSubdirectories() {
        assertEquals("/", formatProjectDirectoryPath(""))
        assertEquals("/", formatProjectDirectoryPath("   "))
        assertEquals("/src", formatProjectDirectoryPath("src"))
        assertEquals("/src/components/cards", formatProjectDirectoryPath("src/components/cards"))
    }
}
