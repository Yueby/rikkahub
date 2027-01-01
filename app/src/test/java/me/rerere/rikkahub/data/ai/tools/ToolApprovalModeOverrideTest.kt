package me.rerere.rikkahub.data.ai.tools

import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.serialization.json.buildJsonObject
import me.rerere.rikkahub.data.ai.ChatRequestFactoryContextDispatchTest
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.ai.tools.local.forTurn
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentPolicyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import kotlin.uuid.Uuid

class ToolApprovalModeOverrideTest {
    private val fixture = ChatRequestFactoryContextDispatchTest()

    @get:Rule
    val directory = fixture.tempFolder

    private val storedModes = mutableMapOf<String, String>()
    private val store = ToolApprovalModeStore(storedModes::get, storedModes::clear) { key, mode ->
        storedModes[key] = mode
    }

    @Test
    fun primaryFallbackAndManualToolsForOneConversationRetainIndependentModes() {
        val context = StubContext().apply { root = directory.newFolder() }
        fixture.withTestEnv(context) { env ->
            val assistant = env.settings.assistants.single().copy(localTools = listOf(LocalToolOption.AppSettings))
            val settings = env.settings.copy(assistants = listOf(assistant))
            val factory = env.requestFactory
            val manual = factory.createContext(settings, env.conversation, emptyList())
            val full = factory.createContext(settings, env.conversation, emptyList(), ToolApprovalMode.FULL)
            val fallback = checkNotNull(
                factory.createFallbackContext(
                    settings,
                    env.conversation,
                    env.fallbackModel.id,
                    emptyList(),
                    ToolApprovalMode.FULL
                )
            )
            val next = factory.createContext(settings, env.conversation, emptyList())
            for (turn in listOf(manual, full, fallback, next)) {
                val patch = turn.tools.single { it.name == "settings_patch" }
                val shouldAsk = turn === manual || turn === next
                assertEquals(shouldAsk, patch.needsApproval(buildJsonObject {}))
                assertEquals(if (shouldAsk) null else ToolApprovalMode.FULL, turn.approvalModeOverride)
            }
            assertEquals(ToolApprovalMode.ASK, ToolApprovalModeStore.forContext(context).modeFlow(assistant.id).value)
        }
    }

    @Test
    fun localSettingsPrivilegesAreScopedAndManualModeRemainsLive() {
        val assistant = Uuid.random()
        store.setMode(assistant, ToolApprovalMode.AUTO)
        val mode = store.modeFlow(assistant)
        val base = SettingsAgentPolicyStore()
        val manual = base.forTurn(mode, null)
        val full = base.forTurn(mode, ToolApprovalMode.FULL)
        val restricted = base.forTurn(mode, ToolApprovalMode.ASK)
        assertFalse(manual.isAllowSensitiveWrites())
        assertTrue(full.isAllowSensitiveWrites())
        assertFalse(base.isAllowSensitiveWrites())
        assertEquals(mapOf(assistant.toString() to ToolApprovalMode.AUTO.name), storedModes)
        store.setMode(assistant, ToolApprovalMode.FULL)
        assertTrue(manual.isAllowSensitiveWrites())
        assertFalse(restricted.isAllowSensitiveWrites())
        assertFalse(base.isAllowSensitiveWrites())
    }

    private class StubContext : ContextWrapper(null) {
        lateinit var root: File
        override fun getApplicationContext() = this
        override fun getFilesDir() = root
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when (method.name) {
                    "getBoolean", "getString" -> args[1]
                    else -> error("Unexpected preferences call: ${method.name}")
                }
            } as SharedPreferences
    }
}
