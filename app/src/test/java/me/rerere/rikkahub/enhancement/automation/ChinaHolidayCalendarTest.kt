package me.rerere.rikkahub.enhancement.automation

import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ChinaHolidayCalendarTest {
    private val weekdays = setOf(1, 2, 3, 4, 5)

    @After
    fun clearDynamicYears() = ChinaHolidayCalendar.clearDynamicYearsForTest()

    @Test
    fun recognizesBothNineDaySpringFestivalHolidaysAndTheirMakeupDays() {
        for (date in listOf(LocalDate.of(2026, 2, 15), LocalDate.of(2027, 2, 5))) {
            assertFalse(ChinaHolidayCalendar.isStatutoryHoliday(date.minusDays(1)))
            assertFalse(ChinaHolidayCalendar.isStatutoryHoliday(date.plusDays(9)))
            repeat(9) { index ->
                val holiday = date.plusDays(index.toLong())
                assertTrue(holiday.toString(), ChinaHolidayCalendar.isStatutoryHoliday(holiday))
                assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(holiday, (1..7).toSet()))
            }
        }
        for (date in listOf("2026-02-14", "2026-02-28", "2027-01-31", "2027-02-14").map(LocalDate::parse)) {
            assertTrue(ChinaHolidayCalendar.isMakeupWorkday(date))
            assertTrue(ChinaHolidayCalendar.matchesWorkdayRule(date, weekdays))
            assertFalse(ChinaHolidayCalendar.isStatutoryHoliday(date))
        }
    }

    @Test
    fun ordinaryWeekendsNeverMatchEvenWhenBothDaysAreSelected() {
        val selected = setOf(1, 6, 7)
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(LocalDate.parse("2027-03-06"), selected))
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(LocalDate.parse("2027-03-07"), selected))
        assertTrue(ChinaHolidayCalendar.matchesWorkdayRule(LocalDate.parse("2027-03-08"), selected))
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(LocalDate.parse("2027-03-09"), selected))
        assertTrue(ChinaHolidayCalendar.matchesWorkdayRule(LocalDate.parse("2027-05-08"), setOf(1)))
    }

    @Test
    fun dateTablesHaveThePublishedNumberOfDaysAndFallBackOutsideSupportedYears() {
        val expected = mapOf(2026 to (33L to 6L), 2027 to (29L to 5L))
        for ((year, counts) in expected) {
            val start = LocalDate.of(year, 1, 1)
            val dates = start.datesUntil(start.plusYears(1)).toList()
            assertTrue(ChinaHolidayCalendar.isSupportedYear(year))
            assertEquals(counts.first.toInt(), dates.count(ChinaHolidayCalendar::isStatutoryHoliday))
            assertEquals(counts.second.toInt(), dates.count(ChinaHolidayCalendar::isMakeupWorkday))
        }
        assertFalse(ChinaHolidayCalendar.isSupportedYear(2028))
        val monday = LocalDate.parse("2028-01-03")
        assertTrue(ChinaHolidayCalendar.matchesWorkdayRule(monday, weekdays))
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(monday, setOf(7)))
        assertFalse(ChinaHolidayCalendar.isStatutoryHoliday(monday))
        assertFalse(ChinaHolidayCalendar.isMakeupWorkday(monday))
    }

    @Test
    fun parsesHolidayCnMetadataAndDatesFromAdjacentYears() {
        val raw = """
            {
              "year": 2028,
              "papers": ["https://example.com/notice"],
              "days": [
                {"name": "元旦", "date": "2027-12-31", "isOffDay": true},
                {"name": "春节", "date": "2028-01-29", "isOffDay": false},
                {"name": "元旦", "date": "2029-01-01", "isOffDay": true}
              ]
            }
        """.trimIndent()

        assertEquals(
            ChinaHolidayYearData(
                year = 2028,
                holidays = setOf(LocalDate.parse("2027-12-31"), LocalDate.parse("2029-01-01")),
                makeupWorkdays = setOf(LocalDate.parse("2028-01-29")),
            ),
            parseHolidayCnJson(raw, 2028, Json),
        )
        assertNull(parseHolidayCnJson(raw, 2029, Json))
    }

    @Test
    fun rejectsMalformedEmptyInvalidAndConflictingPayloads() {
        val cases = listOf(
            "{",
            """{"year":2028,"days":[]}""",
            """{"year":2028,"days":[{"date":"2028-02-30","isOffDay":true}]}""",
            """{"year":2028,"days":[{"date":"2028-2-09","isOffDay":true}]}""",
            """{"year":2028,"days":[{"date":"2030-01-01","isOffDay":true}]}""",
            """{"year":2028,"days":[{"date":"2028-01-01"}]}""",
            """{"year":2028,"days":[
                {"date":"2028-01-03","isOffDay":true},
                {"date":"2028-01-03","isOffDay":false}
            ]}""",
        )
        for (raw in cases) assertNull(raw, parseHolidayCnJson(raw, 2028, Json))
    }

    @Test
    fun registersReplacesAndClearsDynamicDataWithoutChangingBuiltInDates() {
        val holiday = LocalDate.parse("2028-01-03")
        val makeup = LocalDate.parse("2028-01-09")
        val crossYearHoliday = LocalDate.parse("2027-12-31")
        val suppliedHolidays = mutableSetOf(holiday, crossYearHoliday)
        val original = ChinaHolidayYearData(2028, suppliedHolidays, setOf(makeup))
        assertTrue(ChinaHolidayCalendar.registerYearData(original))
        assertFalse(ChinaHolidayCalendar.registerYearData(original))
        suppliedHolidays.clear()

        assertTrue(ChinaHolidayCalendar.hasYearData(2028))
        assertTrue(ChinaHolidayCalendar.isSupportedYear(2028))
        assertTrue(ChinaHolidayCalendar.isStatutoryHoliday(holiday))
        assertTrue(ChinaHolidayCalendar.isStatutoryHoliday(crossYearHoliday))
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(holiday, weekdays))
        assertTrue(ChinaHolidayCalendar.matchesWorkdayRule(makeup, weekdays))

        val replacement = original.copy(holidays = setOf(makeup), makeupWorkdays = emptySet())
        assertTrue(ChinaHolidayCalendar.registerYearData(replacement))
        assertFalse(ChinaHolidayCalendar.isMakeupWorkday(makeup))
        assertFalse(ChinaHolidayCalendar.isStatutoryHoliday(crossYearHoliday))
        assertTrue(ChinaHolidayCalendar.matchesWorkdayRule(holiday, weekdays))
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(makeup, weekdays))

        ChinaHolidayCalendar.clearDynamicYearsForTest()
        assertFalse(ChinaHolidayCalendar.hasYearData(2028))
        assertTrue(ChinaHolidayCalendar.isStatutoryHoliday(LocalDate.parse("2027-01-01")))
        assertTrue(ChinaHolidayCalendar.isMakeupWorkday(LocalDate.parse("2026-01-04")))
    }

    @Test
    fun dateFromItsOwnYearTakesPrecedenceOverAnAdjacentYear() {
        val date = LocalDate.parse("2028-12-31")
        ChinaHolidayCalendar.registerYearData(ChinaHolidayYearData(2028, setOf(date), emptySet()))
        ChinaHolidayCalendar.registerYearData(ChinaHolidayYearData(2029, emptySet(), setOf(date)))

        assertTrue(ChinaHolidayCalendar.isStatutoryHoliday(date))
        assertFalse(ChinaHolidayCalendar.isMakeupWorkday(date))
        assertFalse(ChinaHolidayCalendar.matchesWorkdayRule(date, weekdays))
    }
}
