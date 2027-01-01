package me.rerere.rikkahub.enhancement.automation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import java.time.LocalDate
import java.time.format.DateTimeParseException

data class ChinaHolidayYearData(
    val year: Int,
    val holidays: Set<LocalDate>,
    val makeupWorkdays: Set<LocalDate>,
)

@Serializable
@JsonIgnoreUnknownKeys
private data class HolidayCnYear(val year: Int, val days: List<HolidayCnDay>)

@Serializable
@JsonIgnoreUnknownKeys
private data class HolidayCnDay(val date: String, val isOffDay: Boolean)

fun parseHolidayCnJson(rawJson: String, expectedYear: Int, json: Json): ChinaHolidayYearData? {
    val payload = try {
        json.decodeFromString<HolidayCnYear>(rawJson)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (payload.year != expectedYear || payload.days.isEmpty()) return null

    val holidays = mutableSetOf<LocalDate>()
    val makeupWorkdays = mutableSetOf<LocalDate>()
    for (day in payload.days) {
        val date = try {
            LocalDate.parse(day.date)
        } catch (_: DateTimeParseException) {
            return null
        }
        if (date.year !in (expectedYear.toLong() - 1)..(expectedYear.toLong() + 1)) return null
        if (day.isOffDay) {
            if (date in makeupWorkdays) return null
            holidays.add(date)
        } else {
            if (date in holidays) return null
            makeupWorkdays.add(date)
        }
    }
    return ChinaHolidayYearData(expectedYear, holidays, makeupWorkdays)
}

object ChinaHolidayCalendar {
    // 国办发明电〔2025〕7号、国办发明电〔2026〕10号
    private val builtinHolidays = listOf(
        LocalDate.parse("2026-01-01")..LocalDate.parse("2026-01-03"),
        LocalDate.parse("2026-02-15")..LocalDate.parse("2026-02-23"),
        LocalDate.parse("2026-04-04")..LocalDate.parse("2026-04-06"),
        LocalDate.parse("2026-05-01")..LocalDate.parse("2026-05-05"),
        LocalDate.parse("2026-06-19")..LocalDate.parse("2026-06-21"),
        LocalDate.parse("2026-09-25")..LocalDate.parse("2026-09-27"),
        LocalDate.parse("2026-10-01")..LocalDate.parse("2026-10-07"),
        LocalDate.parse("2027-01-01")..LocalDate.parse("2027-01-03"),
        LocalDate.parse("2027-02-05")..LocalDate.parse("2027-02-13"),
        LocalDate.parse("2027-04-03")..LocalDate.parse("2027-04-05"),
        LocalDate.parse("2027-05-01")..LocalDate.parse("2027-05-05"),
        LocalDate.parse("2027-06-09")..LocalDate.parse("2027-06-09"),
        LocalDate.parse("2027-09-15")..LocalDate.parse("2027-09-15"),
        LocalDate.parse("2027-10-01")..LocalDate.parse("2027-10-07"),
    )

    private val builtinMakeupWorkdays = listOf(
        "2026-01-04", "2026-02-14", "2026-02-28", "2026-05-09", "2026-09-20", "2026-10-10",
        "2027-01-31", "2027-02-14", "2027-05-08", "2027-09-26", "2027-10-09",
    ).map(LocalDate::parse)

    private val builtinYears = setOf(2026, 2027)
    private val builtinDays = buildMap {
        for (range in builtinHolidays) {
            for (epochDay in range.start.toEpochDay()..range.endInclusive.toEpochDay()) {
                put(LocalDate.ofEpochDay(epochDay), true)
            }
        }
        for (date in builtinMakeupWorkdays) put(date, false)
    }

    private data class Snapshot(val years: Set<Int>, val days: Map<LocalDate, Boolean>)

    private val lock = Any()
    private val dynamicYears = sortedMapOf<Int, ChinaHolidayYearData>()

    @Volatile
    private var snapshot = Snapshot(builtinYears, builtinDays)

    fun registerYearData(data: ChinaHolidayYearData): Boolean = synchronized(lock) {
        if (dynamicYears[data.year] == data) return@synchronized false
        dynamicYears[data.year] = data.copy(
            holidays = data.holidays.toSet(),
            makeupWorkdays = data.makeupWorkdays.toSet(),
        )
        val days = buildMap {
            putAll(builtinDays)
            // A date in its own year's notice takes precedence over a neighboring year's entry.
            for (yearData in dynamicYears.values) {
                for (date in yearData.makeupWorkdays) if (date.year != yearData.year) put(date, false)
                for (date in yearData.holidays) if (date.year != yearData.year) put(date, true)
            }
            for (yearData in dynamicYears.values) {
                for (date in yearData.makeupWorkdays) if (date.year == yearData.year) put(date, false)
                for (date in yearData.holidays) if (date.year == yearData.year) put(date, true)
            }
        }
        snapshot = Snapshot(builtinYears + dynamicYears.keys, days)
        true
    }

    fun hasYearData(year: Int): Boolean = year in snapshot.years

    fun isSupportedYear(year: Int): Boolean = hasYearData(year)

    fun isStatutoryHoliday(date: LocalDate): Boolean = snapshot.days[date] == true

    fun isMakeupWorkday(date: LocalDate): Boolean = snapshot.days[date] == false

    fun matchesWorkdayRule(date: LocalDate, daysOfWeek: Set<Int>): Boolean = when (snapshot.days[date]) {
        true -> false
        false -> true
        null -> date.dayOfWeek.value in 1..5 && date.dayOfWeek.value in daysOfWeek
    }

    internal fun clearDynamicYearsForTest() = synchronized(lock) {
        dynamicYears.clear()
        snapshot = Snapshot(builtinYears, builtinDays)
    }
}
