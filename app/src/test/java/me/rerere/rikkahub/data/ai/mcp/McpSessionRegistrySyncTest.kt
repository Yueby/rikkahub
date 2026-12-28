package me.rerere.rikkahub.data.ai.mcp

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mcp4k.types.Tool
import me.rerere.oauth.OAuthAuthorizationLauncher
import me.rerere.oauth.OAuthHttpClient
import me.rerere.oauth.OAuthLoopbackCallbackServer
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis
import kotlin.uuid.Uuid

class McpSessionRegistrySyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val emptyObjectSchema = buildJsonObject {
        put("type", "object")
    }

    private fun serverConfig(
        name: String,
        url: String = "https://example.com/$name",
    ): McpServerConfig.StreamableHTTPServer = McpServerConfig.StreamableHTTPServer(
        id = Uuid.random(),
        commonOptions = McpCommonOptions(
            name = name,
            headers = listOf("Authorization" to "Bearer test-token"),
        ),
        url = url,
    )

    private fun sampleMetadata(
        config: McpServerConfig,
        toolName: String = "tool_${config.commonOptions.name}",
    ): FetchedServerMetadata = FetchedServerMetadata(
        serverId = config.id,
        connectionConfig = config,
        serverTools = listOf(
            Tool(name = toolName, description = "desc for $toolName", inputSchema = emptyObjectSchema)
        ),
        serverSkills = listOf(
            McpSkill(uri = "skill://${config.commonOptions.name}/main", name = "skill_${config.commonOptions.name}")
        ),
        serverInfo = McpServerInfo(title = config.commonOptions.name, version = "1.0.0"),
    )

    private suspend fun withTestEnv(
        servers: List<McpServerConfig>,
        syncMaxConcurrency: Int = SYNC_ALL_MAX_CONCURRENCY,
        connectClientOverride: suspend (mcp4k.client.Client, McpServerConfig) -> Unit = { _, _ -> },
        fetchMetadataOverride: suspend (mcp4k.client.Client, McpServerConfig) -> FetchedServerMetadata,
        block: suspend (TestEnv) -> Unit,
    ) {
        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val appScope = AppScope()
        val dataStoreFile = File(tempFolder.newFolder(), "settings.preferences_pb")
        val countingDataStore = CountingDataStore(
            PreferenceDataStoreFactory.create(scope = storeScope) { dataStoreFile }
        )
        val settingsStore = SettingsStore(countingDataStore, storeScope)
        settingsStore.awaitLoaded()
        settingsStore.update { it.copy(mcpServers = servers) }

        val okHttpClient = OkHttpClient()
        val httpClient = HttpClient(OkHttp) {
            engine { preconfigured = okHttpClient }
        }
        val statusStore = McpStatusStore()
        val oauthCoordinator = McpOAuthCoordinator(
            settingsStore = settingsStore,
            appScope = appScope,
            oauthClient = OAuthHttpClient(okHttpClient),
            discoveryClient = McpOAuthDiscoveryClient(okHttpClient),
            callbackServer = OAuthLoopbackCallbackServer(port = 0, callbackPath = "/oauth/callback"),
            authorizationLauncher = OAuthAuthorizationLauncher { _, _ -> },
            updateStatus = statusStore::update,
        )
        val registry = McpSessionRegistry(
            settingsStore = settingsStore,
            appScope = appScope,
            httpClient = httpClient,
            oauthCoordinator = oauthCoordinator,
            statusStore = statusStore,
            syncMaxConcurrency = syncMaxConcurrency,
            ioDispatcher = Dispatchers.Default,
            connectClientOverride = connectClientOverride,
            fetchMetadataOverride = fetchMetadataOverride,
            logInfo = {},
            logWarn = { _, _ -> },
            logError = { _, _ -> },
        )

        try {
            block(TestEnv(registry, settingsStore, statusStore, countingDataStore))
        } finally {
            servers.forEach { registry.removeClient(it) }
            httpClient.close()
            appScope.coroutineContext.job.cancelAndJoin()
            storeScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `syncAll runs concurrently near slowest server latency and persists in a single batch`() = runBlocking {
        val delaysByName = mapOf(
            "s1" to 150L,
            "s2" to 150L,
            "s3" to 150L,
            "s4" to 260L,
        )
        val servers = delaysByName.keys.map { serverConfig(it) }

        // 基线：模拟修复前的串行执行 + 每会话独立写盘
        var serialMs = 0L
        var serialWrites = 0
        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                delay(delaysByName.getValue(config.commonOptions.name))
                sampleMetadata(config, toolName = "serial_${config.commonOptions.name}")
            },
        ) { env ->
            // 先预热会话
            servers.forEach { env.registry.addClient(it) }
            env.countingDataStore.resetWrites()

            serialMs = measureTimeMillis {
                for (server in servers) {
                    delay(delaysByName.getValue(server.commonOptions.name))
                    val metadata = sampleMetadata(server, toolName = "serial_v2_${server.commonOptions.name}")
                    env.settingsStore.update { old ->
                        old.copy(
                            mcpServers = old.mcpServers.map { stored ->
                                if (stored.id == server.id) stored.applyMetadata(metadata) else stored
                            }
                        )
                    }
                }
            }
            serialWrites = env.countingDataStore.writes.get()
        }

        // 修复后：并发 syncAll + 单次批量持久化
        val activeCount = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)
        var syncPass = 0
        var concurrentMs = 0L
        var concurrentWrites = 0

        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                if (syncPass > 0) {
                    val current = activeCount.incrementAndGet()
                    peakConcurrency.accumulateAndGet(current, ::maxOf)
                    try {
                        delay(delaysByName.getValue(config.commonOptions.name))
                    } finally {
                        activeCount.decrementAndGet()
                    }
                }
                sampleMetadata(config, toolName = "v${syncPass}_${config.commonOptions.name}")
            },
        ) { env ->
            // 先建立已连接会话
            servers.forEach { env.registry.addClient(it) }
            env.countingDataStore.resetWrites()
            syncPass = 1

            concurrentMs = measureTimeMillis {
                env.registry.syncAll()
            }
            concurrentWrites = env.countingDataStore.writes.get()

            assertEquals(1, concurrentWrites)
            assertEquals(servers.size, serialWrites)
            assertTrue(
                "Expected peak concurrency between 2 and $SYNC_ALL_MAX_CONCURRENCY, got ${peakConcurrency.get()}",
                peakConcurrency.get() in 2..SYNC_ALL_MAX_CONCURRENCY,
            )
            assertTrue(
                "Expected concurrent syncAll (${concurrentMs}ms) to be significantly faster than serial baseline (${serialMs}ms)",
                concurrentMs < serialMs * 0.75,
            )

            // 验证所有服务器均已 Connected 且元数据已批量落盘
            val persistedServers = env.settingsStore.settingsFlow.value.mcpServers.associateBy { it.id }
            servers.forEach { server ->
                assertEquals(McpStatus.Connected, env.statusStore.status.value[server.id])
                val stored = persistedServers.getValue(server.id)
                assertEquals(listOf("v1_${server.commonOptions.name}"), stored.commonOptions.tools.map { it.name })
                assertEquals(1, stored.commonOptions.skills.size)
                assertEquals(server.commonOptions.name, stored.commonOptions.serverInfo?.title)
            }
        }

        println(
            "[MCP syncAll benchmark] serial=${serialMs}ms (writes=$serialWrites) -> " +
                "concurrent_batch=${concurrentMs}ms (writes=$concurrentWrites, peakConcurrency=${peakConcurrency.get()})"
        )
    }

    @Test
    fun `syncAll caps active concurrent syncs at Semaphore permit limit`() = runBlocking {
        val servers = (1..8).map { serverConfig("srv$it") }
        val activeCount = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)
        var measureConcurrency = false

        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                if (measureConcurrency) {
                    val current = activeCount.incrementAndGet()
                    peakConcurrency.accumulateAndGet(current, ::maxOf)
                    try {
                        delay(100L)
                    } finally {
                        activeCount.decrementAndGet()
                    }
                }
                sampleMetadata(
                    config,
                    toolName = if (measureConcurrency) "batch_${config.commonOptions.name}" else "init_${config.commonOptions.name}",
                )
            },
        ) { env ->
            servers.forEach { env.registry.addClient(it) }
            env.countingDataStore.resetWrites()
            measureConcurrency = true

            env.registry.syncAll()

            assertEquals(SYNC_ALL_MAX_CONCURRENCY, peakConcurrency.get())
            assertEquals(1, env.countingDataStore.writes.get())
            val persisted = env.settingsStore.settingsFlow.value.mcpServers.associateBy { it.id }
            servers.forEach { server ->
                assertEquals(listOf("batch_${server.commonOptions.name}"), persisted.getValue(server.id).commonOptions.tools.map { it.name })
            }
        }
    }

    @Test
    fun `healthy servers report Connected immediately without waiting for slow server`() = runBlocking {
        val slow = serverConfig("slow")
        val fast1 = serverConfig("fast1")
        val fast2 = serverConfig("fast2")
        val servers = listOf(slow, fast1, fast2)

        val slowStarted = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        var inSyncAll = false

        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                if (inSyncAll && config.id == slow.id) {
                    slowStarted.complete(Unit)
                    releaseSlow.await()
                }
                sampleMetadata(config, toolName = if (inSyncAll) "synced_${config.commonOptions.name}" else "init_${config.commonOptions.name}")
            },
        ) { env ->
            servers.forEach { env.registry.addClient(it) }
            env.countingDataStore.resetWrites()
            inSyncAll = true

            val syncJob = launch { env.registry.syncAll() }

            withTimeout(2_000) {
                slowStarted.await()
                env.statusStore.get(fast1.id).first { it == McpStatus.Connected }
                env.statusStore.get(fast2.id).first { it == McpStatus.Connected }
            }

            // 慢服务器仍在 Connecting，但两个健康服务器已经 Connected
            assertEquals(McpStatus.Connecting, env.statusStore.status.value[slow.id])
            assertEquals(McpStatus.Connected, env.statusStore.status.value[fast1.id])
            assertEquals(McpStatus.Connected, env.statusStore.status.value[fast2.id])
            assertEquals(0, env.countingDataStore.writes.get())

            releaseSlow.complete(Unit)
            syncJob.join()

            assertEquals(McpStatus.Connected, env.statusStore.status.value[slow.id])
            assertEquals(1, env.countingDataStore.writes.get())
        }
    }

    @Test
    fun `partial server failure does not abort other sessions in syncAll`() = runBlocking {
        val ok1 = serverConfig("ok1")
        val broken = serverConfig("broken")
        val ok2 = serverConfig("ok2")
        val servers = listOf(ok1, broken, ok2)
        var failBroken = false

        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                if (failBroken && config.id == broken.id) {
                    throw IllegalStateException("simulated server error")
                }
                sampleMetadata(config, toolName = if (failBroken) "fresh_${config.commonOptions.name}" else "init_${config.commonOptions.name}")
            },
        ) { env ->
            servers.forEach { env.registry.addClient(it) }
            env.countingDataStore.resetWrites()
            failBroken = true

            env.registry.syncAll()

            assertEquals(McpStatus.Connected, env.statusStore.status.value[ok1.id])
            assertEquals(McpStatus.Connected, env.statusStore.status.value[ok2.id])
            assertTrue(env.statusStore.status.value[broken.id] is McpStatus.Error)
            assertEquals(1, env.countingDataStore.writes.get())

            val persisted = env.settingsStore.settingsFlow.value.mcpServers.associateBy { it.id }
            assertEquals(listOf("fresh_ok1"), persisted.getValue(ok1.id).commonOptions.tools.map { it.name })
            assertEquals(listOf("fresh_ok2"), persisted.getValue(ok2.id).commonOptions.tools.map { it.name })
        }
    }

    @Test
    fun `cancelling syncAll flushes already collected metadata and skips persist when empty`() = runBlocking {
        val fast = serverConfig("fast")
        val slow = serverConfig("slow")
        val servers = listOf(fast, slow)

        val slowStarted = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        var blockAll = false
        var inSyncAll = false

        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                if (inSyncAll) {
                    if (blockAll || config.id == slow.id) {
                        if (config.id == slow.id) slowStarted.complete(Unit)
                        releaseSlow.await()
                    }
                }
                sampleMetadata(config, toolName = if (inSyncAll) "partial_${config.commonOptions.name}" else "init_${config.commonOptions.name}")
            },
        ) { env ->
            servers.forEach { env.registry.addClient(it) }
            env.countingDataStore.resetWrites()
            inSyncAll = true

            // 场景 1：fast 已完成、slow 阻塞时取消 -> 应通过 NonCancellable 刷入 fast 的元数据
            val partialJob = launch {
                try {
                    env.registry.syncAll()
                } catch (_: CancellationException) {
                    // expected
                }
            }
            withTimeout(2_000) {
                slowStarted.await()
                env.statusStore.get(fast.id).first { it == McpStatus.Connected }
            }
            partialJob.cancelAndJoin()

            assertEquals(1, env.countingDataStore.writes.get())
            val persisted = env.settingsStore.settingsFlow.value.mcpServers.associateBy { it.id }
            assertEquals(listOf("partial_fast"), persisted.getValue(fast.id).commonOptions.tools.map { it.name })
            assertEquals(listOf("init_slow"), persisted.getValue(slow.id).commonOptions.tools.map { it.name })

            // 场景 2：尚无任何服务器完成时取消 -> 批次为空，不应触发写盘
            env.countingDataStore.resetWrites()
            blockAll = true
            val emptyJob = launch {
                try {
                    env.registry.syncAll()
                } catch (_: CancellationException) {
                    // expected
                }
            }
            delay(80L)
            emptyJob.cancelAndJoin()

            assertEquals(0, env.countingDataStore.writes.get())
        }
    }

    @Test
    fun `batch persist skips removed or reconfigured servers and preserves concurrent user edits`() = runBlocking {
        val removed = serverConfig("removed")
        val reconfigured = serverConfig("reconfigured", url = "https://example.com/old")
        val edited = serverConfig("edited")
        val blocker = serverConfig("blocker")
        val servers = listOf(removed, reconfigured, edited, blocker)

        val blockerStarted = CompletableDeferred<Unit>()
        val releaseBlocker = CompletableDeferred<Unit>()
        var inSyncAll = false

        withTestEnv(
            servers = servers,
            fetchMetadataOverride = { _, config ->
                if (inSyncAll && config.id == blocker.id) {
                    blockerStarted.complete(Unit)
                    releaseBlocker.await()
                }
                sampleMetadata(config, toolName = if (inSyncAll) "synced_${config.commonOptions.name}" else "init_${config.commonOptions.name}")
            },
        ) { env ->
            servers.forEach { env.registry.addClient(it) }
            inSyncAll = true

            val syncJob = launch { env.registry.syncAll() }

            // 等待前三个服务器完成元数据拉取并进入收集器，blocker 仍阻塞批次提交
            withTimeout(2_000) {
                blockerStarted.await()
                env.statusStore.get(removed.id).first { it == McpStatus.Connected }
                env.statusStore.get(reconfigured.id).first { it == McpStatus.Connected }
                env.statusStore.get(edited.id).first { it == McpStatus.Connected }
            }

            // 在最终批量写盘前模拟用户并发编辑设置
            env.settingsStore.update { old ->
                old.copy(
                    mcpServers = old.mcpServers
                        .filterNot { it.id == removed.id }
                        .map { cfg ->
                            when (cfg.id) {
                                reconfigured.id -> (cfg as McpServerConfig.StreamableHTTPServer).copy(
                                    url = "https://example.com/new"
                                )
                                edited.id -> cfg.clone(
                                    commonOptions = cfg.commonOptions.copy(forwardInstructions = true)
                                )
                                else -> cfg
                            }
                        }
                )
            }
            env.countingDataStore.resetWrites()

            releaseBlocker.complete(Unit)
            syncJob.join()

            assertEquals(1, env.countingDataStore.writes.get())
            val finalServers = env.settingsStore.settingsFlow.value.mcpServers.associateBy { it.id }

            // 已删除的服务器不能被批量写回
            assertNull(finalServers[removed.id])

            // 连接参数已变更的服务器不能被旧连接的元数据覆盖
            val finalReconfigured = finalServers.getValue(reconfigured.id) as McpServerConfig.StreamableHTTPServer
            assertEquals("https://example.com/new", finalReconfigured.url)
            assertEquals(listOf("init_reconfigured"), finalReconfigured.commonOptions.tools.map { it.name })

            // 非连接参数的用户编辑应保留，同时合并最新同步的工具
            val finalEdited = finalServers.getValue(edited.id)
            assertTrue(finalEdited.commonOptions.forwardInstructions)
            assertEquals(listOf("synced_edited"), finalEdited.commonOptions.tools.map { it.name })
        }
    }

    @Test
    fun `single server addClient preserves immediate persistence`() = runBlocking {
        val server = serverConfig("single")

        withTestEnv(
            servers = listOf(server),
            fetchMetadataOverride = { _, config ->
                sampleMetadata(config, toolName = "single_tool")
            },
        ) { env ->
            env.countingDataStore.resetWrites()

            env.registry.addClient(server)

            assertEquals(McpStatus.Connected, env.statusStore.status.value[server.id])
            assertEquals(1, env.countingDataStore.writes.get())
            val stored = env.settingsStore.settingsFlow.value.mcpServers.single { it.id == server.id }
            assertEquals(listOf("single_tool"), stored.commonOptions.tools.map { it.name })
            assertFalse(stored.commonOptions.tools.isEmpty())
        }
    }
}

private class TestEnv(
    val registry: McpSessionRegistry,
    val settingsStore: SettingsStore,
    val statusStore: McpStatusStore,
    val countingDataStore: CountingDataStore,
)

private class CountingDataStore(
    private val delegate: DataStore<Preferences>,
) : DataStore<Preferences> {
    val writes = AtomicInteger(0)

    fun resetWrites() {
        writes.set(0)
    }

    override val data: Flow<Preferences> = delegate.data

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        writes.incrementAndGet()
        return delegate.updateData(transform)
    }
}
