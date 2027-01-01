package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.ai.tools.withApprovalMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.enhancement.automation.AutomationHolidayMode
import me.rerere.rikkahub.enhancement.automation.AutomationRunRecord
import me.rerere.rikkahub.enhancement.automation.AutomationRunStatus
import me.rerere.rikkahub.enhancement.automation.AutomationStore
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.AUTOMATION_DELETE
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.AUTOMATION_LIST
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.AUTOMATION_TOGGLE
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.AUTOMATION_UPSERT
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class AutomationAgentToolsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val store by lazy { AutomationStore(folder.root.resolve("tasks.json"), Json) }
    private val current = Assistant(name = "Current")
    private val default = Assistant(name = "Default")
    private val chat = Model()
    private val image = Model(type = ModelType.IMAGE)
    private val disabled = Model()
    private val settings = Settings(
        assistantId = default.id,
        assistants = listOf(current, default),
        providers = listOf(
            ProviderSetting.OpenAI(models = listOf(chat, image)),
            ProviderSetting.OpenAI(enabled = false, models = listOf(disabled)),
        ),
    )
    private var environment = AutomationEnvironmentSnapshot(
        phoneUseSupported = true, shizukuStatus = "READY", phoneUseBackend = "SHIZUKU", hasDevicePin = false,
        canScheduleExactAlarms = true, ignoringBatteryOptimizations = false, floatingWindowReady = true,
    )
    private var reschedules = 0
    private val adapter by lazy { StoreAutomationAgentAdapter(store, { reschedules++ }) { environment } }
    private var automated = false
    private val tools by lazy {
        createAutomationAgentTools(adapter, { settings }, current.id, isAutomationRun = { automated }).associateBy { it.name }
    }

    private suspend fun call(name: String, input: String = "{}"): JsonObject {
        val output = tools.getValue(name).execute(Json.parseToJsonElement(input)).single() as UIMessagePart.Text
        return Json.parseToJsonElement(output.text).jsonObject
    }

    @Test
    fun automatedRunsCanListButCannotCreateEditToggleOrDeleteTasks() = runBlocking {
        val id = call(AUTOMATION_UPSERT, """{"name":"Existing","prompt":"Read"}""").requireText("id")
        val original = store.load()
        automated = true
        assertEquals(1, call(AUTOMATION_LIST).getValue("tasks").jsonArray.size)
        listOf(
            AUTOMATION_UPSERT to """{"name":"New","prompt":"Create","approvalMode":"FULL"}""",
            AUTOMATION_UPSERT to """{"id":"$id","name":"Changed"}""",
            AUTOMATION_TOGGLE to """{"id":"$id","enabled":false}""",
            AUTOMATION_DELETE to """{"id":"$id"}""",
        ).forEach { (name, input) ->
            assertEquals(AUTOMATION_MUTATION_BLOCKED, call(name, input).text("error"))
        }
        assertEquals(original, store.load())
        assertEquals(1, reschedules)
    }

    @Test
    fun enablingUnlockDefaultsToRelockingUnlessExplicitlyDisabled() = runBlocking {
        val id = call(AUTOMATION_UPSERT, """{"name":"Existing","prompt":"Check"}""").requireText("id")
        assertEquals(true, call(AUTOMATION_UPSERT, """{"id":"$id","unlockBeforeRun":true}""").flag("relockAfterRun"))
        call(AUTOMATION_UPSERT, """{"id":"$id","unlockBeforeRun":false}""")
        call(AUTOMATION_UPSERT, """{"id":"$id","unlockBeforeRun":true,"relockAfterRun":false}""")
        val edited = call(AUTOMATION_UPSERT, """{"id":"$id","name":"Renamed"}""")
        assertEquals(true, edited.flag("unlockBeforeRun"))
        assertEquals(false, edited.flag("relockAfterRun"))
    }

    @Test
    fun onlyCurrentAssistantSeesRunSummaryAndConversation() = runBlocking {
        val own = call(AUTOMATION_UPSERT, """{"name":"Own","prompt":"Check"}""").requireText("id")
        val other = call(AUTOMATION_UPSERT, """{"name":"Other","prompt":"Check","assistantId":"${default.id}"}""").requireText("id")
        for (id in listOf(own, other)) {
            store.updateTask(id) {
                it.copy(
                    lastStatus = AutomationRunStatus.SUCCESS,
                    lastSummary = "summary-$id",
                    lastConversationId = id,
                    recentRuns = List(7) { index ->
                        AutomationRunRecord(
                            startedAt = 7L - index,
                            finishedAt = 8L - index,
                            status = AutomationRunStatus.SUCCESS,
                            summary = "api_key=private-$index",
                            conversationId = id,
                            isRetry = index == 0,
                        )
                    },
                )
            }
        }
        val tasks = call(AUTOMATION_LIST).getValue("tasks").jsonArray
        assertEquals("summary-$own", tasks.first().jsonObject.text("lastSummary"))
        assertEquals(own, tasks.first().jsonObject.text("lastConversationId"))
        val history = tasks.first().jsonObject.getValue("recentRuns").jsonArray
        assertEquals(listOf(7L, 6L, 5L, 4L, 3L), history.map { it.jsonObject.getValue("startedAt").jsonPrimitive.long })
        assertEquals("api_key=[REDACTED]", history.first().jsonObject.text("summary"))
        assertEquals(true, history.first().jsonObject.flag("isRetry"))
        val single = call(AUTOMATION_LIST, """{"id":"$other"}""").getValue("tasks").jsonArray.single()
        val edit = call(AUTOMATION_UPSERT, """{"id":"$other","name":"Edited"}""")
        for (entry in listOf(tasks.last().jsonObject, single.jsonObject, edit)) {
            assertEquals(other, entry.text("id"))
            assertEquals("SUCCESS", entry.text("lastStatus"))
            assertEquals(default.name, entry.text("assistantName"))
            assertFalse("lastSummary" in entry)
            assertFalse("lastConversationId" in entry)
            assertFalse("recentRuns" in entry)
        }
        val reassigned = call(AUTOMATION_UPSERT, """{"id":"$other","assistantId":"${current.id}"}""")
        assertFalse("lastSummary" in reassigned)
        assertFalse("lastConversationId" in reassigned)
        assertTrue(reassigned.getValue("recentRuns").jsonArray.isEmpty())
        assertEquals(7, store.getById(other)!!.recentRuns.size)
        val anonymousList = createAutomationAgentTools(adapter, { settings }).single { it.name == AUTOMATION_LIST }
        val anonymousOutput = anonymousList.execute(buildJsonObject {}).single() as UIMessagePart.Text
        val anonymousTasks = Json.parseToJsonElement(anonymousOutput.text).jsonObject.getValue("tasks").jsonArray
        assertEquals(2, anonymousTasks.size)
        anonymousTasks.forEach {
            assertFalse("lastSummary" in it.jsonObject)
            assertFalse("lastConversationId" in it.jsonObject)
            assertFalse("recentRuns" in it.jsonObject)
        }
    }

    @Test
    fun listsAndInspectsTasksWithoutPinAccess() = runBlocking {
        val first = call(AUTOMATION_UPSERT, """{"name":"First","prompt":"Review"}""")
        val id = first.requireText("id")
        assertEquals(current.id.toString(), first.text("assistantId"))
        assertEquals(current.name, first.text("assistantName"))
        assertEquals("WEEKLY", first.text("scheduleType"))
        assertEquals(Json.parseToJsonElement("[1,2,3,4,5]"), first["daysOfWeek"])
        assertEquals(Json.parseToJsonElement("""["18:05"]"""), first["times"])
        assertEquals("FULL", first.text("approvalMode"))
        assertEquals(false, first.flag("unlockBeforeRun"))
        assertEquals(false, first.flag("relockAfterRun"))
        assertNotNull(first.getValue("nextTriggerAtMillis").jsonPrimitive.longOrNull)
        call(AUTOMATION_UPSERT, """{"name":"Second","prompt":"Review"}""")
        val all = call(AUTOMATION_LIST)
        assertEquals(2, all.getValue("tasks").jsonArray.size)
        val env = all.getValue("environment").jsonObject
        assertEquals(false, env.flag("hasDevicePin"))
        assertTrue(env.requireText("note").contains("manually"))
        environment = environment.copy(hasDevicePin = true)
        val single = call(AUTOMATION_LIST, """{"id":"$id"}""")
        assertEquals(id, single.getValue("tasks").jsonArray.single().jsonObject.text("id"))
        val safe = single.getValue("environment").jsonObject
        assertEquals(true, safe.flag("hasDevicePin"))
        assertEquals(
            setOf("phoneUseSupported", "shizukuStatus", "phoneUseBackend", "hasDevicePin", "canScheduleExactAlarms",
                "ignoringBatteryOptimizations", "floatingWindowReady"),
            safe.keys,
        )
        assertTrue("error" in call(AUTOMATION_LIST, """{"id":"unknown"}"""))
        assertEquals(2, reschedules)
    }

    @Test
    fun oversizedListsRetainIdsAndCanBeContinued() = runBlocking {
        val first = call(AUTOMATION_UPSERT, """{"name":"First","prompt":"${"x".repeat(15000)}"}""")
        val second = call(AUTOMATION_UPSERT, """{"name":"Second","prompt":"${"y".repeat(15000)}"}""")
        val page = call(AUTOMATION_LIST)
        assertEquals(first["id"], page.getValue("tasks").jsonArray.single().jsonObject["id"])
        val next = call(AUTOMATION_LIST, """{"offset":${page.getValue("nextOffset")}}""")
        assertEquals(second["id"], next.getValue("tasks").jsonArray.single().jsonObject["id"])
        assertFalse("nextOffset" in next)
        val large = call(AUTOMATION_UPSERT, """{"name":"Large","prompt":"${"z".repeat(25000)}"}""")
        assertEquals(store.load().last().id, large.requireText("id"))
        assertEquals(true, large.flag("truncated"))
    }

    @Test
    fun editsPreserveRuntimeAndClearOverridesAndFixedConversationWhenRequested() = runBlocking {
        val saved = call(
            AUTOMATION_UPSERT,
            """{"name":"Report","prompt":"Review","times":["18:05","00:00","18:05"],"daysOfWeek":[2,6],
                "modelIdOverride":"${chat.id}","reasoningLevelOverride":"HIGH","approvalMode":"ASK",
                "unlockBeforeRun":true,"timeoutSeconds":900}""",
        )
        val id = saved.requireText("id")
        val original = store.getById(id)!!
        assertEquals(listOf("00:00", "18:05"), original.times.map { it.toDisplayString() })
        assertEquals(setOf(2, 6), original.daysOfWeek)
        assertEquals(chat.id.toString(), original.modelIdOverride)
        assertEquals(ReasoningLevel.HIGH, original.reasoningLevelOverride)
        assertEquals(ToolApprovalMode.ASK, original.approvalMode)
        assertTrue(original.unlockBeforeRun && original.relockAfterRun)
        assertEquals(600, original.timeoutSeconds)
        val ran = original.copy(
            fixedConversationId = "fixed", lastRunAt = 123L, lastStatus = AutomationRunStatus.SUCCESS,
            lastSummary = "Done", lastConversationId = "last",
        )
        store.updateTask(id) { ran }
        call(AUTOMATION_UPSERT, """{"id":"$id","name":"Renamed","enabled":false}""")
        assertEquals(ran.copy(name = "Renamed", enabled = false, configRevision = 1L), store.getById(id))
        call(AUTOMATION_UPSERT, """{"id":"$id","modelIdOverride":"","reasoningLevelOverride":"","assistantId":"${default.id}"}""")
        val updated = store.getById(id)!!
        assertNull(updated.modelIdOverride)
        assertNull(updated.reasoningLevelOverride)
        assertNull(updated.fixedConversationId)
        assertEquals("last", updated.lastConversationId)
        assertFalse(updated.enabled)
        assertEquals(3, reschedules)
    }

    @Test
    fun rejectsInvalidFieldsBeforeWriting() = runBlocking {
        listOf(
            """"times":["24:00"]""", """"times":["07:60"]""", """"times":["7:02"]""", """"times":[]""",
            """"daysOfWeek":[0]""", """"daysOfWeek":[8]""", """"daysOfWeek":[]""", """"daysOfWeek":["1"]""",
            """"assistantId":"${Uuid.random()}"""", """"modelIdOverride":"invalid"""",
            """"modelIdOverride":"${disabled.id}"""", """"modelIdOverride":"${image.id}"""",
            """"scheduleType":"ONCE","oneShotEpochMillis":1""", """"scheduleType":"ONCE"""",
            """"reasoningLevelOverride":"bad"""", """"id":"unknown"""", """"devicePin":"forbidden"""",
            """"cnHolidayMode":"OTHER"""", """"randomOffsetMinutes":1.5""", """"retryOnFailure":"true"""",
            """"guardWhenScreenActive":1""", """"skipNext":"true"""",
        ).forEach { field ->
            val result = call(AUTOMATION_UPSERT, """{"name":"Test","prompt":"Check",$field}""")
            assertTrue("$field -> $result", "error" in result)
            assertFalse(result.toString().contains("forbidden"))
        }
        assertTrue("error" in call(AUTOMATION_UPSERT, """{"prompt":"Check"}"""))
        assertTrue("error" in call(AUTOMATION_UPSERT, """{"name":"Test"}"""))
        assertEquals(0, reschedules)
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun unsupportedDeviceClampsUnlockAndNullFollowsAssistant() = runBlocking {
        environment = environment.copy(phoneUseSupported = false)
        val snapshot = call(AUTOMATION_LIST).getValue("environment").jsonObject
        assertEquals(setOf("phoneUseSupported", "canScheduleExactAlarms", "ignoringBatteryOptimizations"), snapshot.keys)
        assertEquals(false, snapshot.flag("phoneUseSupported"))
        val future = System.currentTimeMillis() + 3600000
        val result = call(
            AUTOMATION_UPSERT,
            """{"name":"Test","prompt":"Check","unlockBeforeRun":true,"relockAfterRun":true,"timeoutSeconds":1,
                "guardWhenScreenActive":true,"randomOffsetMinutes":30,"skipNext":true,
                "scheduleType":"ONCE","oneShotEpochMillis":$future,"modelIdOverride":"${chat.id}","reasoningLevelOverride":"OFF"}""",
        )
        assertEquals(future, result.getValue("nextTriggerAtMillis").jsonPrimitive.long)
        assertEquals(false, result.flag("unlockBeforeRun"))
        assertEquals(false, result.flag("relockAfterRun"))
        assertEquals(false, result.flag("guardWhenScreenActive"))
        assertEquals(0, result.number("randomOffsetMinutes", -1))
        assertEquals(false, result.flag("skipNext"))
        assertEquals(JsonNull, result["skipNextTriggerAtMillis"])
        assertEquals(30, result.number("timeoutSeconds", 0))
        val cleared = call(AUTOMATION_UPSERT, """{"id":${result["id"]},"modelIdOverride":null,"reasoningLevelOverride":null}""")
        assertEquals(JsonNull, cleared["modelIdOverride"])
        assertEquals(JsonNull, cleared["reasoningLevelOverride"])
        assertEquals(2, reschedules)
    }

    @Test
    fun workdaysOnlyRequiresAWeeklyScheduleAndAtLeastOneWeekday() = runBlocking {
        val id = call(AUTOMATION_UPSERT, """{"name":"Workdays","prompt":"Check","cnHolidayMode":"WORKDAYS_ONLY"}""")
            .requireText("id")
        val future = System.currentTimeMillis() + 3_600_000L
        val original = store.getById(id)
        for (invalid in listOf(
            """"scheduleType":"DAILY","cnHolidayMode":"WORKDAYS_ONLY"""",
            """"scheduleType":"ONCE","oneShotEpochMillis":$future,"cnHolidayMode":"WORKDAYS_ONLY"""",
            """"daysOfWeek":[6,7]""",
        )) {
            assertTrue("error" in call(AUTOMATION_UPSERT, """{"id":"$id",$invalid}"""))
            assertEquals(original, store.getById(id))
        }
        val daily = call(AUTOMATION_UPSERT, """{"id":"$id","scheduleType":"DAILY"}""")
        assertEquals("NONE", daily.text("cnHolidayMode"))
        call(AUTOMATION_UPSERT, """{"id":"$id","scheduleType":"WEEKLY","cnHolidayMode":"WORKDAYS_ONLY"}""")
        val once = call(AUTOMATION_UPSERT, """{"id":"$id","scheduleType":"ONCE","oneShotEpochMillis":$future}""")
        assertEquals("NONE", once.text("cnHolidayMode"))
    }

    @Test
    fun writesReadsAndClearsRecurringOptionsWithOneReschedulePerMutation() = runBlocking {
        val created = call(
            AUTOMATION_UPSERT,
            """{"name":"Workdays","prompt":"Check","cnHolidayMode":"WORKDAYS_ONLY","randomOffsetMinutes":45,
                "retryOnFailure":true,"guardWhenScreenActive":true,"skipNext":true}""",
        )
        val id = created.requireText("id")
        val task = store.getById(id)!!
        assertEquals(AutomationHolidayMode.WORKDAYS_ONLY, task.cnHolidayMode)
        assertEquals(30, task.randomOffsetMinutes)
        assertTrue(task.retryOnFailure && task.guardWhenScreenActive)
        assertNotNull(task.skipNextTriggerAtMillis)
        assertEquals(true, created.flag("skipNext"))
        assertTrue(created.getValue("nextTriggerAtMillis").jsonPrimitive.long > task.skipNextTriggerAtMillis!!)
        val listed = call(AUTOMATION_LIST, """{"id":"$id"}""").getValue("tasks").jsonArray.single().jsonObject
        assertEquals(created, listed)
        val partial = call(AUTOMATION_UPSERT, """{"id":"$id","retryOnFailure":false}""")
        assertEquals(false, partial.flag("retryOnFailure"))
        assertEquals(created["skipNextTriggerAtMillis"], partial["skipNextTriggerAtMillis"])
        val cleared = call(AUTOMATION_UPSERT, """{"id":"$id","skipNext":false}""")
        assertEquals(false, cleared.flag("skipNext"))
        assertEquals(JsonNull, cleared["skipNextTriggerAtMillis"])
        val edited = call(AUTOMATION_UPSERT, """{"id":"$id","randomOffsetMinutes":-5,"skipNext":true}""")
        assertEquals(0, edited.number("randomOffsetMinutes", -1))
        assertEquals(true, edited.flag("skipNext"))
        assertEquals(4, reschedules)
    }

    @Test
    fun omittedEnabledPreservesConcurrentDisableAndExpiredRunsCannotBeReenabled() = runBlocking {
        val saved = call(AUTOMATION_UPSERT, """{"name":"Original","prompt":"Check"}""")
        val id = saved.requireText("id")
        val stale = store.getById(id)!!
        store.setEnabled(id, false)
        val edited = adapter.editTask(stale.copy(name = "Renamed"), enabled = null)
        assertFalse(edited.enabled)
        val once = call(AUTOMATION_UPSERT, """{"id":"$id","scheduleType":"ONCE","oneShotEpochMillis":1}""")
        assertEquals(false, once.flag("enabled"))
        assertTrue("error" in call(AUTOMATION_TOGGLE, """{"id":"$id","enabled":true}"""))
        assertFalse(store.getById(id)!!.enabled)
        assertEquals(3, reschedules)
    }

    @Test
    fun togglesAndDeletesRescheduleAlarms() = runBlocking {
        val id = call(AUTOMATION_UPSERT, """{"name":"Test","prompt":"Review"}""").requireText("id")
        val off = call(AUTOMATION_TOGGLE, """{"id":"$id","enabled":false}""")
        assertEquals(JsonNull, off["nextTriggerAtMillis"])
        assertFalse(store.getById(id)!!.enabled)
        val on = call(AUTOMATION_TOGGLE, """{"id":"$id","enabled":true}""")
        assertNotNull(on.getValue("nextTriggerAtMillis").jsonPrimitive.longOrNull)
        assertTrue(store.getById(id)!!.enabled)
        assertEquals(deletionResult("Test"), call(AUTOMATION_DELETE, """{"id":"$id"}"""))
        assertNull(store.getById(id))
        assertTrue("error" in call(AUTOMATION_DELETE, """{"id":"$id"}"""))
        assertEquals(4, reschedules)
    }

    @Test
    fun onlyListingIsReadOnly() {
        val args = buildJsonObject {}
        assertEquals(setOf(AUTOMATION_LIST, AUTOMATION_UPSERT, AUTOMATION_TOGGLE, AUTOMATION_DELETE), tools.keys)
        tools.forEach { (name, tool) ->
            assertTrue(name in SettingsAgentToolNames.ALL)
            ToolApprovalMode.entries.forEach { mode ->
                val wrapped = tool.withApprovalMode({ mode })
                assertEquals("$name in $mode", name != AUTOMATION_LIST && mode != ToolApprovalMode.FULL, wrapped.needsApproval(args))
            }
        }
    }
}
