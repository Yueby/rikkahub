package me.rerere.rikkahub.enhancement.automation

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class ChinaHolidaySyncManager internal constructor(
    private val cacheDir: File,
    private val json: Json,
    private val fetcher: suspend (Int) -> String?,
    private val cooldownStore: CooldownStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, okHttpClient: OkHttpClient, json: Json) : this(
        cacheDir = File(context.filesDir, "automation/holidays"),
        json = json,
        fetcher = holidayFetcher(okHttpClient, json),
        cooldownStore = preferenceCooldownStore(context),
    )

    internal interface CooldownStore {
        fun lastFailureAt(year: Int): Long?
        fun setLastFailureAt(year: Int, timestamp: Long?)
    }

    private val cacheLoadMutex = Mutex()
    private val syncMutex = Mutex()

    @Volatile
    private var cacheLoaded = false

    suspend fun loadCachedYears() {
        if (cacheLoaded) return
        withContext(Dispatchers.IO) {
            cacheLoadMutex.withLock {
                if (cacheLoaded) return@withLock
                for (file in cacheDir.listFiles().orEmpty()) {
                    val year = file.nameWithoutExtension.toIntOrNull() ?: continue
                    if (year !in SUPPORTED_YEARS || file.name != "$year.json" || !file.isFile) continue
                    val data = try {
                        file.source().buffer().use { it.readBoundedJson() }
                            ?.let { parseHolidayCnJson(it, year, json) }
                    } catch (_: IOException) {
                        null
                    }
                    if (data != null) ChinaHolidayCalendar.registerYearData(data)
                }
                cacheLoaded = true
            }
        }
    }

    internal fun needsSync(tasks: List<AutomationTask>, nowMillis: Long, zoneId: ZoneId): Boolean =
        missingYears(tasks, nowMillis, zoneId).isNotEmpty()

    suspend fun syncIfNeeded(
        tasks: List<AutomationTask>,
        nowMillis: Long = this.nowMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val years = missingYears(tasks, nowMillis, zoneId)
        if (years.isEmpty()) return false
        loadCachedYears()
        return withContext(Dispatchers.IO) {
            syncMutex.withLock {
                var updated = false
                for (year in years) {
                    if (ChinaHolidayCalendar.hasYearData(year)) continue
                    val lastFailure = cooldownStore.lastFailureAt(year)
                    if (lastFailure != null && nowMillis - lastFailure < FAILURE_COOLDOWN_MS) continue

                    val data = try {
                        val raw = fetcher(year)?.takeIf { it.encodeToByteArray().size <= MAX_JSON_BYTES }
                        raw?.let { payload ->
                            parseHolidayCnJson(payload, year, json)?.also { writeCache(year, payload) }
                        }
                    } catch (_: IOException) {
                        null
                    }
                    if (data == null) {
                        cooldownStore.setLastFailureAt(year, nowMillis)
                    } else {
                        ChinaHolidayCalendar.registerYearData(data)
                        cooldownStore.setLastFailureAt(year, null)
                        updated = true
                    }
                }
                updated
            }
        }
    }

    private fun writeCache(year: Int, raw: String) {
        cacheDir.mkdirs()
        val temporary = File.createTempFile("$year-", ".tmp", cacheDir)
        try {
            temporary.outputStream().use {
                it.write(raw.encodeToByteArray())
                it.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                File(cacheDir, "$year.json").toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temporary.delete()
        }
    }

    companion object {
        private val SUPPORTED_YEARS = 2020..2100
        private const val FAILURE_COOLDOWN_MS = 12 * 60 * 60 * 1000L
        private const val MAX_JSON_BYTES = 256L * 1024

        private fun missingYears(tasks: List<AutomationTask>, nowMillis: Long, zoneId: ZoneId): List<Int> {
            val hasWorkdayTasks = tasks.any {
                it.enabled && it.scheduleType == AutomationScheduleType.WEEKLY &&
                    it.cnHolidayMode == AutomationHolidayMode.WORKDAYS_ONLY
            }
            if (!hasWorkdayTasks) return emptyList()

            val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
            return setOf(today.year, today.plusDays(45).year)
                .filter { it in SUPPORTED_YEARS && !ChinaHolidayCalendar.hasYearData(it) }
        }

        internal fun holidayFetcher(client: OkHttpClient, json: Json): suspend (Int) -> String? {
            val http = client.newBuilder()
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
            return { year ->
                sequenceOf(
                    "https://cdn.jsdelivr.net/gh/NateScarlet/holiday-cn@master/$year.json",
                    "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/$year.json",
                ).firstNotNullOfOrNull { url ->
                    try {
                        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                            val body = response.body
                            if (!response.isSuccessful || body.contentLength() > MAX_JSON_BYTES) {
                                return@use null
                            }
                            body.source().readBoundedJson()?.takeIf { parseHolidayCnJson(it, year, json) != null }
                        }
                    } catch (_: IOException) {
                        null
                    }
                }
            }
        }

        private fun BufferedSource.readBoundedJson(): String? =
            if (request(MAX_JSON_BYTES + 1)) null else readUtf8()

        private fun preferenceCooldownStore(context: Context): CooldownStore {
            val preferences = context.getSharedPreferences("automation_holiday_sync", Context.MODE_PRIVATE)
            return object : CooldownStore {
                override fun lastFailureAt(year: Int): Long? =
                    preferences.getLong(year.toString(), Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE }

                override fun setLastFailureAt(year: Int, timestamp: Long?) {
                    val edit = preferences.edit()
                    if (timestamp == null) edit.remove(year.toString()) else edit.putLong(year.toString(), timestamp)
                    edit.apply()
                }
            }
        }
    }
}
