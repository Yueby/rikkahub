package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionKind
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionPermissions
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import me.rerere.rikkahub.enhancement.extensions.SnapshotVerificationFailureReason
import me.rerere.rikkahub.enhancement.extensions.paginateSourceLines
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.staleToolApprovalMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionFilesToolUITest {
    @get:Rule
    val folder = TemporaryFolder()

    private val repo by lazy { ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder())) }
    private val policy = SettingsAgentPolicyStore()

    @Test
    fun `ToolUIRegistry registers extension_files with localized generic title`() {
        assertEquals(
            R.string.ex_agent_edit_extension,
            ToolUIRegistry.genericTitleRes(SettingsAgentToolNames.EXTENSION_FILES),
        )
        assertEquals(
            SettingsAgentToolNames.EXTENSION_FILES,
            ToolUIRegistry.resolve(SettingsAgentToolNames.EXTENSION_FILES).toolName,
        )
    }

    @Test
    fun `action titles stay action-only without leaking names, IDs, or paths`() {
        val createScript = makeContext(
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = """{"id":"novel-hud","manifest":{"id":"novel-hud","name":"小说面板","kind":"script","capabilities":[],"permissions":{}},"source":"export const x = 1;","operations":[]}""",
        )
        assertEquals("创建扩展项目", formatExtensionFilesActionTitle(createScript))

        val createLibWithExtra = makeContext(
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = """{"id":"ui-lib","manifest":{"id":"ui-lib","name":"UI 工具库","kind":"library","moduleMode":"esm","capabilities":[],"permissions":{}},"source":"export const y = 1;","operations":[{"op":"create_file","relativePath":"src/a.js","content":"export const a = 1;"}]}""",
        )
        assertEquals("创建公共库（2 项）", formatExtensionFilesActionTitle(createLibWithExtra))

        val batchEdit = makeContext(
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = """{"id":"novel-hud","revision":"rev1","capabilities":[],"permissions":{},"operations":[
                {"op":"create_file","relativePath":"src/a.js","content":"1"},
                {"op":"move","from":"old/b.js","to":"src/b.js"},
                {"op":"delete","relativePath":"tmp"}
            ]}""",
        )
        assertEquals("修改扩展项目（3 项）", formatExtensionFilesActionTitle(batchEdit))

        val streaming = ToolUIContext(
            tool = UIMessagePart.Tool(
                toolCallId = "stream-1",
                toolName = SettingsAgentToolNames.EXTENSION_FILES,
                input = """{"id":"novel-hud","manifest":{"name":"secret""",
                streamingInputChars = 32,
            ),
            arguments = JsonObject(emptyMap()),
            content = null,
            loading = true,
        )
        assertEquals("修改扩展项目", formatExtensionFilesActionTitle(streaming))
    }

    @Test
    fun `friendlyExtensionErrorText and staleToolApprovalMessage localize project and approval errors and redact secrets`() {
        val staleTool = Json.parseToJsonElement(
            """{"error":"Extension changed or was disabled. Request a new tool approval.","code":"stale_tool_approval"}""",
        )
        assertEquals(STALE_TOOL_APPROVAL_MESSAGE, staleToolApprovalMessage(staleTool))
        assertEquals(STALE_TOOL_APPROVAL_MESSAGE, friendlyExtensionErrorText(staleTool))
        assertEquals(STALE_TOOL_APPROVAL_MESSAGE, staleTool.editErrorText())

        val staleRevision = Json.parseToJsonElement(
            """{"error":"Extension project changed.","errorCode":"STALE_REVISION"}""",
        )
        assertTrue(friendlyExtensionErrorText(staleRevision)!!.contains("重新读取最新版本"))

        val upsertMultiFile = Json.parseToJsonElement(
            """{"error":"Use extension_edit or extension_files to change project files, entry, or module mode"}""",
        )
        assertTrue(friendlyExtensionErrorText(upsertMultiFile)!!.contains("extension_files"))

        val opStepEditError = Json.parseToJsonElement(
            """{"op":"edit_file","operationIndex":2,"relativePath":"src/panel.js","error":"Ambiguous","errorCode":"AMBIGUOUS_MATCH","editIndex":1}""",
        )
        val formattedStep = friendlyExtensionErrorText(opStepEditError)!!
        assertTrue(formattedStep.contains("第 3 步"))
        assertTrue(formattedStep.contains("src/panel.js"))
        assertTrue(formattedStep.contains("第 2 处匹配到多段原文"))

        val sensitiveBlocked = Json.parseToJsonElement(
            """{"error":"Sensitive writes are disabled for network permissions"}""",
        )
        assertTrue(friendlyExtensionErrorText(sensitiveBlocked)!!.contains("敏感写入权限"))

        val libraryChanged = Json.parseToJsonElement(
            """{"op":"add_dependency","operationIndex":1,"libraryId":"math-kit","error":"Library changed, review again: math-kit"}""",
        )
        assertTrue(friendlyExtensionErrorText(libraryChanged)!!.contains("第 2 步"))
        assertTrue(friendlyExtensionErrorText(libraryChanged)!!.contains("摘要已变更"))

        val secretFallback = Json.parseToJsonElement(
            """{"error":"Unexpected failure with Bearer top_secret_12345"}""",
        )
        val redacted = friendlyExtensionErrorText(secretFallback)!!
        assertFalse(redacted.contains("top_secret_12345"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `previewExtensionFiles integrates with parseExtensionFilesPlan across all operation types and host risks`() = runBlocking {
        policy.setAllowSensitiveWrites(true)
        val libV1 = repo.createProject(
            ExtensionManifest(
                id = "fmt-lib",
                name = "格式化库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            "export const fmt = (v) => String(v);",
        )
        val host = repo.createProject(
            ExtensionManifest(
                id = "story-hud",
                name = "剧情面板",
                capabilities = setOf(ExtensionCapability.RENDER, ExtensionCapability.PROMPT),
                permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("api.example.com")),
            ),
            "const oldEntry = true;",
        ) {
            createFile("old/config.txt", "mode = short")
            createFile("old/discard/notes.txt", "remove me")
        }

        val batchArgs = buildJsonObject {
            put("id", host.manifest.id)
            put("revision", host.revision)
            put("capabilities", Json.encodeToJsonElement(host.manifest.capabilities))
            put("permissions", Json.encodeToJsonElement(host.manifest.permissions))
            putJsonArray("operations") {
                add(buildJsonObject {
                    put("op", "move")
                    put("from", "old")
                    put("to", "src/nested")
                })
                add(buildJsonObject {
                    put("op", "create_directory")
                    put("relativePath", "generated")
                })
                add(buildJsonObject {
                    put("op", "create_file")
                    put("relativePath", "src/start.js")
                    put("content", "import { fmt } from '@lib/fmt-lib';\nexport const start = fmt(1);")
                })
                add(buildJsonObject {
                    put("op", "convert_to_esm")
                })
                add(buildJsonObject {
                    put("op", "set_entry")
                    put("relativePath", "src/start.js")
                })
                add(buildJsonObject {
                    put("op", "delete")
                    put("relativePath", "src/nested/discard")
                })
                add(buildJsonObject {
                    put("op", "edit_file")
                    put("relativePath", "src/nested/config.txt")
                    putJsonArray("edits") {
                        add(buildJsonObject {
                            put("oldText", "short")
                            put("newText", "long")
                        })
                    }
                })
                add(buildJsonObject {
                    put("op", "add_dependency")
                    put("libraryId", libV1.manifest.id)
                    put("version", libV1.manifest.version)
                    put("digest", libV1.contentDigest)
                })
            }
        }

        val simulation = previewExtensionFiles(repo, policy, batchArgs)
        assertFalse(simulation.toString(), "error" in simulation)
        // 只读模拟不得落盘
        assertEquals(host, repo.project(host.manifest.id))

        val context = makeContext(
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = batchArgs.toString(),
            approvalState = ToolApprovalState.Pending(),
        )
        val parsed = parseExtensionFilesPlan(
            context = context,
            simulation = simulation,
            existing = host,
            libraryNames = mapOf(libV1.manifest.id to libV1.manifest.name),
        )
        assertNotNull(parsed)
        parsed!!
        assertEquals("剧情面板", parsed.displayName)
        assertEquals("esm", parsed.moduleMode)
        assertEquals("src/start.js", parsed.entry)
        assertEquals(8, parsed.operations.size)

        val moveOp = parsed.operations[0]
        assertEquals(ExtensionFileOpType.MOVE, moveOp.opType)
        assertEquals("old", moveOp.fromPath)
        assertEquals("src/nested", moveOp.toPath)
        assertEquals(true, moveOp.isDirectory)
        assertEquals(2, moveOp.fileCount)
        assertTrue(moveOp.affectedPaths.contains("old/config.txt"))

        val deleteOp = parsed.operations[5]
        assertEquals(ExtensionFileOpType.DELETE, deleteOp.opType)
        assertEquals("src/nested/discard", deleteOp.relativePath)
        assertEquals(true, deleteOp.isDirectory)
        assertEquals(1, deleteOp.fileCount)

        val editOp = parsed.operations[6]
        assertEquals(ExtensionFileOpType.EDIT_FILE, editOp.opType)
        assertEquals(listOf(7), editOp.matchOffsets)
        assertEquals(7, editOp.edits.single().matchOffset)

        val depOp = parsed.operations[7]
        assertEquals(ExtensionFileOpType.ADD_DEPENDENCY, depOp.opType)
        assertEquals("fmt-lib", depOp.libraryId)
        assertEquals("1.0.0", depOp.targetLibrary?.version)
        assertEquals(libV1.contentDigest, depOp.targetLibrary?.digest)
        assertEquals("格式化库", depOp.targetLibrary?.displayName)

        val risk = parsed.hostPermissionRisk
        assertNotNull(risk)
        assertTrue(risk!!.hasNetworkAccess)
        assertTrue(risk.hasKvAccess)
        assertEquals(listOf("api.example.com"), risk.allowedDomains)
        assertEquals(listOf("fmt-lib"), risk.dependencyIds)
    }

    @Test
    fun `dependency update captures before and after version and digest and detects stale simulation`() = runBlocking {
        val libV1 = repo.createProject(
            ExtensionManifest("util-lib", "工具库", version = "1.0.0", kind = ExtensionKind.LIBRARY, moduleMode = ExtensionModuleMode.ESM),
            "export const v = 1;",
        )
        val host = repo.createProject(
            ExtensionManifest("host-app", "宿主", moduleMode = ExtensionModuleMode.ESM),
            "import { v } from '@lib/util-lib'; export const out = v;",
        ) {
            lockLibrary(libV1.manifest.id, libV1.contentDigest)
        }
        val libV1Changed = repo.mutateProject(libV1.manifest.id, libV1.revision) {
            writeFile(libV1.manifest.entry, "export const v = 2;")
        }

        val upgradeArgs = buildJsonObject {
            put("id", host.manifest.id)
            put("revision", host.revision)
            put("capabilities", JsonArray(emptyList()))
            put("permissions", buildJsonObject {
                put("kv", false)
                put("allowedDomains", JsonArray(emptyList()))
            })
            putJsonArray("operations") {
                add(buildJsonObject {
                    put("op", "update_dependency")
                    put("libraryId", libV1.manifest.id)
                    put("version", "1.0.0")
                    put("digest", libV1Changed.contentDigest)
                })
            }
        }

        val sim = previewExtensionFiles(repo, policy, upgradeArgs)
        assertFalse(sim.toString(), "error" in sim)
        val parsed = parseExtensionFilesPlan(
            context = makeContext(SettingsAgentToolNames.EXTENSION_FILES, upgradeArgs.toString(), approvalState = ToolApprovalState.Pending()),
            simulation = sim,
            existing = host,
        )!!
        val depOp = parsed.operations.single()
        assertEquals(ExtensionFileOpType.UPDATE_DEPENDENCY, depOp.opType)
        assertEquals("1.0.0", depOp.previousLibrary?.version)
        assertEquals("1.0.0", depOp.targetLibrary?.version)
        assertEquals(libV1.contentDigest, depOp.previousLibrary?.digest)
        assertEquals(libV1Changed.contentDigest, depOp.targetLibrary?.digest)
        assertFalse(depOp.previousLibrary?.digest == depOp.targetLibrary?.digest)
        assertNotNull(parsed.hostPermissionRisk)
        assertFalse(parsed.hostPermissionRisk!!.hasNetworkAccess)

        // 源库再次变更后，模拟应立刻返回过期/摘要不匹配风险
        repo.mutateProject(libV1.manifest.id, libV1Changed.revision) {
            writeFile(libV1.manifest.entry, "export const v = 3;")
        }
        val staleSim = previewExtensionFiles(repo, policy, upgradeArgs)
        assertTrue("error" in staleSim)
        assertTrue(friendlyExtensionErrorText(staleSim)!!.contains("摘要已变更"))
    }

    @Test
    fun `extension_edit relativePath and simulated matchOffsets work and redact secrets`() = runBlocking {
        val project = repo.createProject(
            ExtensionManifest("multi-kit", "多文件扩展"),
            "const entry = 1;",
        ) {
            createFile("src/nested/helper.js", "const prefix = 0;\nconst label = 'old';")
        }
        val editArgs = buildJsonObject {
            put("id", project.manifest.id)
            put("revision", project.revision)
            put("relativePath", "src/nested/helper.js")
            putJsonArray("edits") {
                add(buildJsonObject {
                    put("oldText", "'old'")
                    put("newText", "'new'")
                })
                add(buildJsonObject {
                    put("oldText", "prefix")
                    put("newText", "renamed")
                })
            }
        }
        val sim = previewExtensionEdit(repo, policy, editArgs)
        assertFalse(sim.toString(), "error" in sim)

        val context = makeContext(
            toolName = SettingsAgentToolNames.EXTENSION_EDIT,
            input = editArgs.toString(),
            approvalState = ToolApprovalState.Pending(),
        )
        assertEquals("src/nested/helper.js", extractExtensionEditRelativePath(context, sim))
        val parsed = applySimulatedEditMatchOffsets(parseAgentTextEdits(context), sim)
        assertNotNull(parsed)
        val offsets = listOf("const prefix = 0;\nconst label = ".length, "const ".length)
        assertEquals(offsets, parsed!!.edits.map { it.matchOffset })

        val filesArgs = buildJsonObject {
            put("id", project.manifest.id)
            put("revision", project.revision)
            putJsonArray("capabilities") {}
            putJsonObject("permissions") {}
            putJsonArray("operations") {
                add(buildJsonObject {
                    put("op", "edit_file")
                    put("relativePath", "src/nested/helper.js")
                    put("edits", editArgs.getValue("edits"))
                })
            }
        }
        val filesSim = previewExtensionFiles(repo, policy, filesArgs)
        val filesContext = makeContext(SettingsAgentToolNames.EXTENSION_FILES, filesArgs.toString(), approvalState = ToolApprovalState.Pending())
        val filesPlan = requireNotNull(parseExtensionFilesPlan(filesContext, simulation = filesSim))
        assertEquals(offsets, filesPlan.operations.single().edits.map { it.matchOffset })

        // 原项目修改后，previewExtensionEdit 应返回 STALE_REVISION 风险
        repo.mutateProject(project.manifest.id, project.revision) {
            writeFile("src/nested/helper.js", "const prefix = 0;\nconst label = 'changed';")
        }
        val stale = previewExtensionEdit(repo, policy, editArgs)
        assertTrue("error" in stale)
        assertTrue(friendlyExtensionErrorText(stale)!!.contains("重新读取最新版本"))
    }

    @Test
    fun `extension_get multi-file path, project meta, and searchResults helpers redact and count properly`() {
        val searchOutput = Json.parseToJsonElement(
            """{
                "id":"multi-kit",
                "name":"多文件扩展",
                "entry":"main.js",
                "relativePath":"src/nested/util.js",
                "kind":"script",
                "moduleMode":"esm",
                "fileCount":3,
                "directoryCount":1,
                "lockedLibraryCount":2,
                "searchResults":[
                    {"relativePath":"src/nested/util.js","hits":[{"offset":0,"matchOffsets":[4,18],"text":"needle"}]},
                    {"relativePath":"src/ui.js","hits":[{"offset":0,"matchOffsets":[10],"text":"needle"}]}
                ]
            }""",
        ) as JsonObject
        val ctx = makeContext(
            toolName = SettingsAgentToolNames.EXTENSION_GET,
            input = """{"id":"multi-kit","query":"needle"}""",
            output = searchOutput.toString(),
        )
        assertEquals("src/nested/util.js", extractExtensionGetDisplayPath(ctx))
        assertEquals(3, countExtensionProjectSearchMatches(searchOutput))
        assertEquals(listOf("src/nested/util.js", "src/ui.js"), extractExtensionSearchHitPaths(searchOutput["searchResults"] as JsonArray))
        assertEquals("ESM · 3 个文件 / 1 个目录 · 锁定 2 个库", formatExtensionGetProjectMeta(searchOutput))

        // 默认入口且入参未显式指定 relativePath 时不冗余显示
        val defaultEntryOutput = """{"id":"single-kit","name":"单文件","entry":"main.js","relativePath":"main.js","kind":"script","moduleMode":"classic","fileCount":1,"directoryCount":0,"lockedLibraryCount":0}"""
        val singleCtx = makeContext(SettingsAgentToolNames.EXTENSION_GET, """{"id":"single-kit"}""", defaultEntryOutput)
        assertNull(extractExtensionGetDisplayPath(singleCtx))
        assertNull(formatExtensionGetProjectMeta(Json.parseToJsonElement(defaultEntryOutput) as JsonObject))
    }

    @Test
    fun `redactToolArguments and parseExtensionFilesPlan never leak free-text secrets`() {
        val secretArgs = Json.parseToJsonElement(
            """{
                "id":"demo-kit",
                "revision":"rev1",
                "capabilities":[],
                "permissions":{"kv":false,"allowedDomains":[]},
                "operations":[
                    {"op":"create_file","relativePath":"src/a.js","content":"const key = 'sk-secret998877';"},
                    {"op":"edit_file","relativePath":"src/b.js","edits":[{"oldText":"Bearer old_tok_12345","newText":"password=new_secret_678"}]}
                ]
            }""",
        )
        for (tool in listOf(
            SettingsAgentToolNames.EXTENSION_FILES,
            SettingsAgentToolNames.EXTENSION_UPSERT,
            SettingsAgentToolNames.EXTENSION_DELETE,
        )) {
            val redacted = redactToolArguments(tool, secretArgs).toString()
            assertFalse(redacted.contains("sk-secret998877"))
            assertFalse(redacted.contains("old_tok_12345"))
            assertFalse(redacted.contains("new_secret_678"))
        }

        val ctx = makeContext(SettingsAgentToolNames.EXTENSION_FILES, secretArgs.toString())
        val parsed = parseExtensionFilesPlan(ctx)!!
        assertFalse(parsed.operations[0].createdContent!!.contains("sk-secret998877"))
        assertTrue(parsed.operations[0].createdContent!!.contains("[REDACTED]"))
        assertFalse(parsed.operations[1].edits.single().oldText.contains("old_tok_12345"))
        assertFalse(parsed.operations[1].edits.single().newText.contains("new_secret_678"))
    }

    @Test
    fun `inspectDependencyOperationSource verifies exact digest, redacts secrets, paginates full source, and never leaks into preview output`() = runBlocking {
        val secretLine = "const auth = 'Bearer super_secret_token_999'; const key = 'sk-secret123456';"
        val longEntry = buildString {
            appendLine(secretLine)
            for (i in 2..260) {
                appendLine("export const helper$i = () => $i;")
            }
        }
        val lib = repo.createProject(
            ExtensionManifest(
                id = "sec-lib",
                name = "脱敏测试库",
                version = "1.0.0",
                kind = ExtensionKind.LIBRARY,
                moduleMode = ExtensionModuleMode.ESM,
            ),
            longEntry,
        ) {
            createFile("src/extra.js", "export const extra = 'ok';")
        }
        val host = repo.createProject(
            ExtensionManifest("sec-host", "宿主", moduleMode = ExtensionModuleMode.ESM),
            "export const x = 1;",
        )
        val addArgs = buildJsonObject {
            put("id", host.manifest.id)
            put("revision", host.revision)
            put("capabilities", JsonArray(emptyList()))
            put("permissions", buildJsonObject {
                put("kv", false)
                put("allowedDomains", JsonArray(emptyList()))
            })
            putJsonArray("operations") {
                add(buildJsonObject {
                    put("op", "add_dependency")
                    put("libraryId", lib.manifest.id)
                    put("version", lib.manifest.version)
                    put("digest", lib.contentDigest)
                })
            }
        }

        // previewExtensionFiles 不得向工具输出/AI 泄漏库源码
        val sim = previewExtensionFiles(repo, policy, addArgs)
        assertFalse(sim.toString(), "error" in sim)
        assertFalse(sim.toString().contains("helper260"))
        assertFalse(sim.toString().contains("super_secret_token_999"))

        val plan = requireNotNull(
            parseExtensionFilesPlan(
                context = makeContext(SettingsAgentToolNames.EXTENSION_FILES, addArgs.toString(), approvalState = ToolApprovalState.Pending()),
                simulation = sim,
                existing = host,
            ),
        )
        val op = plan.operations.single()
        val inspection = inspectDependencyOperationSource(
            op = op,
            hostExtension = host,
            installedLibraries = listOf(lib),
        )
        assertTrue(inspection is DependencySourceInspection.Verified)
        inspection as DependencySourceInspection.Verified
        assertTrue(inspection.anyRedacted)
        assertEquals(listOf("main.js", "src/extra.js"), inspection.files.map { it.path })

        val mainItem = inspection.files.first()
        assertTrue(mainItem.isEntry)
        assertTrue(mainItem.redacted)
        val mainSource = requireNotNull(mainItem.target.newContent)
        assertFalse(mainSource.contains("super_secret_token_999"))
        assertFalse(mainSource.contains("sk-secret123456"))
        assertTrue(mainSource.contains("[REDACTED]"))

        // 可通过分页查阅到 260 行完整源码
        val page2 = paginateSourceLines(mainSource, pageIndex = 1)
        assertEquals(2, page2.totalPages)
        assertTrue(page2.lines.any { it.lineNumber == 260 && "helper260" in it.text })
    }

    @Test
    fun `inspectDependencyOperationSource blocks mismatched current versions and compares verified upgrades`() = runBlocking {
        val libV1 = repo.createProject(
            ExtensionManifest("ver-lib", "版本库", version = "1.0.0", kind = ExtensionKind.LIBRARY, moduleMode = ExtensionModuleMode.ESM),
            "export const ver = 'v1';",
        ) {
            createFile("src/keep.js", "export const keep = 1;")
            createFile("src/old.js", "export const removed = true;")
        }
        val host = repo.createProject(
            ExtensionManifest("ver-host", "宿主", moduleMode = ExtensionModuleMode.ESM),
            "import { ver } from '@lib/ver-lib'; export const out = ver;",
        ) {
            lockLibrary(libV1.manifest.id, libV1.contentDigest)
        }
        val libV2 = repo.mutateProject(libV1.manifest.id, libV1.revision) {
            writeFile("main.js", "export const ver = 'v2-updated';")
            delete("src/old.js")
            createFile("src/new.js", "export const added = true;")
        }

        val upgradeArgs = buildJsonObject {
            put("id", host.manifest.id)
            put("revision", host.revision)
            put("capabilities", JsonArray(emptyList()))
            put("permissions", buildJsonObject {
                put("kv", false)
                put("allowedDomains", JsonArray(emptyList()))
            })
            putJsonArray("operations") {
                add(buildJsonObject {
                    put("op", "update_dependency")
                    put("libraryId", libV1.manifest.id)
                    put("version", "1.0.0")
                    put("digest", libV2.contentDigest)
                })
            }
        }
        val sim = previewExtensionFiles(repo, policy, upgradeArgs)
        val plan = requireNotNull(
            parseExtensionFilesPlan(
                context = makeContext(SettingsAgentToolNames.EXTENSION_FILES, upgradeArgs.toString(), approvalState = ToolApprovalState.Pending()),
                simulation = sim,
                existing = host,
            ),
        )
        val upgradeOp = plan.operations.single()

        // 双方快照均匹配摘要时，返回完整增删改与未变更文件列表
        val bothVerified = inspectDependencyOperationSource(upgradeOp, host, listOf(libV2))
        assertTrue(bothVerified is DependencySourceInspection.Verified)
        bothVerified as DependencySourceInspection.Verified
        assertNull(bothVerified.secondaryWarning)
        val statusByPath = bothVerified.files.associate { it.path to it.status }
        assertEquals(DependencyFileAuditStatus.MODIFIED, statusByPath["main.js"])
        assertEquals(DependencyFileAuditStatus.ADDED, statusByPath["src/new.js"])
        assertEquals(DependencyFileAuditStatus.REMOVED, statusByPath["src/old.js"])
        assertEquals(DependencyFileAuditStatus.UNCHANGED, statusByPath["src/keep.js"])

        // 宿主完成升级到 v2 后，再将源库修改为 v3
        val upgradedHost = repo.mutateProject(host.manifest.id, host.revision) {
            lockLibrary(libV1.manifest.id, libV2.contentDigest)
        }

        // 源库再次变动为 v3 后，对仍锁定 v1 的旧宿主绝不能误展示 v3 的源码给审批 v2 摘要的请求
        val libV3 = repo.mutateProject(libV1.manifest.id, libV2.revision) {
            writeFile("main.js", "export const ver = 'v3-unreviewed-secret';")
        }
        val blocked = inspectDependencyOperationSource(upgradeOp, host, listOf(libV3))
        assertTrue(blocked is DependencySourceInspection.Unverified)
        blocked as DependencySourceInspection.Unverified
        assertEquals(SnapshotVerificationFailureReason.DIGEST_MISMATCH, blocked.reason)
        assertFalse(blocked.message.contains("v3-unreviewed-secret"))

        // 若本地既无匹配源库也无匹配锁库，返回 NOT_FOUND
        val missing = inspectDependencyOperationSource(upgradeOp, host, emptyList())
        assertTrue(missing is DependencySourceInspection.Unverified)
        assertEquals(SnapshotVerificationFailureReason.NOT_FOUND, (missing as DependencySourceInspection.Unverified).reason)

        // 升级完成后，旧快照已从宿主和源库消失，但目标快照仍可通过宿主锁校验，给出明确提示
        val targetOnly = inspectDependencyOperationSource(upgradeOp, upgradedHost, listOf(libV3))
        assertTrue(targetOnly is DependencySourceInspection.Verified)
        targetOnly as DependencySourceInspection.Verified
        assertNotNull(targetOnly.secondaryWarning)
        assertEquals("export const ver = 'v2-updated';", targetOnly.files.first { it.path == "main.js" }.target.newContent)
        assertNull(targetOnly.files.first { it.path == "main.js" }.target.oldContent)
    }

    private fun makeContext(
        toolName: String,
        input: String,
        output: String? = null,
        approvalState: ToolApprovalState = ToolApprovalState.Auto,
    ): ToolUIContext {
        val tool = UIMessagePart.Tool(
            toolCallId = "call-$toolName",
            toolName = toolName,
            input = input,
            output = output?.let { listOf(UIMessagePart.Text(it)) }.orEmpty(),
            approvalState = approvalState,
        )
        return ToolUIContext(
            tool = tool,
            arguments = Json.parseToJsonElement(input),
            content = output?.let { Json.parseToJsonElement(it) },
            loading = false,
        )
    }
}
