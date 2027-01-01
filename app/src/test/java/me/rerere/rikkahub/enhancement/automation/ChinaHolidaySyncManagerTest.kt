package me.rerere.rikkahub.enhancement.automation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ChinaHolidaySyncManagerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Shanghai")
    private val workdayTask = AutomationTask(
        name = "Workday task",
        assistantId = "assistant",
        prompt = "Run the task",
        daysOfWeek = setOf(1),
        times = listOf(AutomationTimeOfDay(9, 0)),
        cnHolidayMode = AutomationHolidayMode.WORKDAYS_ONLY,
    )
    private val tasks = listOf(workdayTask)
    private val cacheDir get() = File(temporaryFolder.root, "automation/holidays")
    private val cooldown = TestCooldownStore()
    private var now = on("2028-01-02")

    @After
    fun clearDynamicYears() = ChinaHolidayCalendar.clearDynamicYearsForTest()

    @Test
    fun neverFetchesWithoutAnEnabledWeeklyWorkdayTask() = runTest {
        val manager = manager { error("Unexpected request for $it") }
        assertFalse(manager.syncIfNeeded(emptyList(), zoneId = zone))
        val inactiveTasks = listOf(
            workdayTask.copy(enabled = false),
            workdayTask.copy(scheduleType = AutomationScheduleType.DAILY),
            workdayTask.copy(scheduleType = AutomationScheduleType.ONCE),
            workdayTask.copy(cnHolidayMode = AutomationHolidayMode.NONE),
        )
        assertFalse(manager.syncIfNeeded(inactiveTasks, zoneId = zone))
        assertFalse(cacheDir.exists())
    }

    @Test
    fun startsFetchingNextYearExactlyFortyFiveDaysAheadInTheSchedulingZone() = runTest {
        val requested = mutableListOf<Int>()
        val manager = manager { year ->
            requested += year
            calendarJson(year)
        }
        val beforeWindow = Instant.parse("2027-11-16T15:59:59Z").toEpochMilli()
        val startOfWindow = Instant.parse("2027-11-16T16:00:00Z").toEpochMilli()

        assertFalse(manager.syncIfNeeded(tasks, beforeWindow, zone))
        assertTrue(requested.isEmpty())
        assertTrue(manager.syncIfNeeded(tasks, startOfWindow, zone))
        assertFalse(manager.syncIfNeeded(tasks, startOfWindow, zone))
        assertEquals(listOf(2028), requested)
    }

    @Test
    fun restoresValidatedCacheOnColdStartAndIgnoresCorruptOrNoncanonicalFiles() = runTest {
        val raw = calendarJson(2028)
        assertTrue(manager { raw }.syncIfNeeded(tasks, zoneId = zone))
        assertEquals(raw, File(cacheDir, "2028.json").readText())
        assertEquals(listOf("2028.json"), cacheDir.list()?.toList())
        File(cacheDir, "2029.json").writeText(raw)
        File(cacheDir, "2030.json").writeText("{")
        File(cacheDir, "+2031.json").writeText(calendarJson(2031))
        File(cacheDir, "2032.json.tmp").writeText(calendarJson(2032))
        File(cacheDir, "2101.json").writeText(calendarJson(2101))
        ChinaHolidayCalendar.clearDynamicYearsForTest()

        val coldStart = manager { error("Unexpected request for $it") }
        coldStart.loadCachedYears()

        assertTrue(ChinaHolidayCalendar.hasYearData(2028))
        assertTrue(ChinaHolidayCalendar.isStatutoryHoliday(LocalDate.parse("2028-01-03")))
        assertTrue(ChinaHolidayCalendar.isMakeupWorkday(LocalDate.parse("2028-01-09")))
        for (year in listOf(2029, 2030, 2031, 2032, 2101)) assertFalse(ChinaHolidayCalendar.hasYearData(year))
        assertFalse(coldStart.syncIfNeeded(tasks, zoneId = zone))
    }

    @Test
    fun coolsDownFailuresPerYearAcrossManagerInstancesAndClearsCooldownOnSuccess() = runTest {
        now = on("2028-12-01")
        val requested = mutableListOf<Int>()
        val first = manager { year ->
            requested += year
            if (year == 2028) null else calendarJson(year)
        }
        assertTrue(first.syncIfNeeded(tasks, zoneId = zone))
        assertEquals(listOf(2028, 2029), requested)
        assertEquals(now, cooldown.lastFailureAt(2028))
        assertNull(cooldown.lastFailureAt(2029))

        val second = manager { year ->
            requested += year
            calendarJson(year)
        }
        now += 12 * 60 * 60 * 1000L - 1
        assertFalse(second.syncIfNeeded(tasks, zoneId = zone))
        assertEquals(listOf(2028, 2029), requested)
        now++
        assertTrue(second.syncIfNeeded(tasks, zoneId = zone))
        assertEquals(listOf(2028, 2029, 2028), requested)
        assertNull(cooldown.lastFailureAt(2028))
    }

    @Test
    fun rejectsDamagedDownloadsBeforeWritingOrRegistering() = runTest {
        val manager = manager { """{"year":2028,"days":[{"date":"2028-02-30","isOffDay":true}]}""" }

        assertFalse(manager.syncIfNeeded(tasks, zoneId = zone))
        assertFalse(ChinaHolidayCalendar.hasYearData(2028))
        assertFalse(File(cacheDir, "2028.json").exists())
        assertEquals(now, cooldown.lastFailureAt(2028))
    }

    @Test
    fun concurrentSyncCallsFetchTheSameMissingYearOnce() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val requested = mutableListOf<Int>()
        val manager = manager { year ->
            requested += year
            started.complete(Unit)
            finish.await()
            calendarJson(year)
        }
        val first = async { manager.syncIfNeeded(tasks, zoneId = zone) }
        started.await()
        val second = async { manager.syncIfNeeded(tasks, zoneId = zone) }
        finish.complete(Unit)

        assertTrue(first.await())
        assertFalse(second.await())
        assertEquals(listOf(2028), requested)
    }

    @Test
    fun fallsBackToGitHubWhenTheCdnReturnsNotFoundInvalidOrOversizedData() = runTest {
        for ((status, body) in listOf(404 to "", 200 to "{", 200 to " ".repeat(256 * 1024 + 1))) {
            val requested = mutableListOf<String>()
            val validJson = calendarJson(2028)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requested += request.url.toString()
                val cdn = request.url.host == "cdn.jsdelivr.net"
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (cdn) status else 200)
                    .message("Test response")
                    .body((if (cdn) body else validJson).toResponseBody())
                    .build()
            }.build()

            assertEquals(validJson, ChinaHolidaySyncManager.holidayFetcher(client, Json)(2028))
            assertEquals(
                listOf(
                    "https://cdn.jsdelivr.net/gh/NateScarlet/holiday-cn@master/2028.json",
                    "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/2028.json",
                ),
                requested,
            )
        }
    }

    @Test
    fun syncedHolidaysAndMakeupDaysChangeTheNextScheduledRunIn2028() = runTest {
        val before = AutomationScheduleCalculator.nextTriggerAtMillis(workdayTask, now, zone)
        assertEquals(on("2028-01-03", 9), before)

        assertTrue(manager { calendarJson(it) }.syncIfNeeded(tasks, zoneId = zone))

        val after = AutomationScheduleCalculator.nextTriggerAtMillis(workdayTask, now, zone)
        assertEquals(on("2028-01-09", 9), after)
    }

    private fun manager(fetcher: suspend (Int) -> String?) =
        ChinaHolidaySyncManager(cacheDir, Json, fetcher, cooldown) { now }

    private fun on(date: String, hour: Int = 0) =
        LocalDate.parse(date).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun calendarJson(year: Int) = """
        {"year":$year,"days":[
            {"name":"元旦","date":"$year-01-03","isOffDay":true},
            {"name":"元旦","date":"$year-01-09","isOffDay":false}
        ]}
    """.trimIndent()

    private class TestCooldownStore : ChinaHolidaySyncManager.CooldownStore {
        private val failures = mutableMapOf<Int, Long>()

        override fun lastFailureAt(year: Int): Long? = failures[year]

        override fun setLastFailureAt(year: Int, timestamp: Long?) {
            if (timestamp == null) failures.remove(year) else failures[year] = timestamp
        }
    }
}
