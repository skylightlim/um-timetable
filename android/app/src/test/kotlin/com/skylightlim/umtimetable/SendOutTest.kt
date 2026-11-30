package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** What a deadline shares, and a class's days and weekly rule for the calendar (made-up course). */
class SendOutTest {
    private val kl = ZoneId.of("Asia/Kuala_Lumpur")
    private val course = Course("ABC1001", "Made-up Course", "Made-up", 1, 0)
    private fun d(s: String): LocalDate = LocalDate.parse(s)

    @Test fun deadline() {
        val due = ZonedDateTime.of(2030, 3, 5, 23, 59, 0, 0, kl).toInstant().toEpochMilli()
        assertEquals("Lab 2 report\nABC1001 Made-up Course\nDue Tue 5 Mar 2030, 23:59\nhttps://example.com/1",
            SendOut.dueText("Lab 2 report", SendOut.courseText("ABC1001", "Made-up Course"), due, "https://example.com/1", kl))
        // Without a course or a page, no empty lines.
        assertEquals("Lab 2 report\nDue Tue 5 Mar 2030, 23:59", SendOut.dueText("Lab 2 report", SendOut.courseText("", ""), due, "", kl))
    }

    @Test fun weeklyRuleEndsInUtc() {
        assertEquals("FREQ=WEEKLY;UNTIL=20270115T155959Z", SendOut.weekly(d("2027-01-15"), kl))
    }

    @Test fun classDays() {
        val friday = Session(5, 540, 660, "Lecture", "DK1", null, course)
        // From a Tuesday in the mid-semester break: its Friday isn't a class day, nor are Christmas and New Year's Day.
        val days = CalendarExport.days(friday, d("2026-12-01"))
        assertEquals(d("2026-12-11"), days.first())
        assertEquals(d("2027-01-15"), days.last())
        assertFalse(d("2026-12-25") in days)
        assertFalse(d("2027-01-01") in days)
        // From its own day: that day too.
        assertEquals(d("2026-12-18"), CalendarExport.days(friday, d("2026-12-18")).first())
    }

    @Test fun everyClassDayHasAnEventOfItsOwn() {
        val monday = Session(1, 480, 600, "Lecture", "DK1", null, course)
        val later = Session(1, 840, 960, "Lecture", "DK1", null, course)
        val keys = CalendarExport.events(Timetable(listOf(monday, later)), emptyList(), d("2026-12-07")).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
