package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What Settings › Google Calendar puts in: classes on their teaching days only, and exams to come (made-up timetable). */
class CalendarExportTest {
    private val course = Course("ABC1001", "Made-up Course", "Made-up", 1, 0)
    private fun session(day: Int, start: Int, end: Int) = Session(day, start, end, "Lecture", "DK1", null, course)
    private val tt = Timetable(listOf(session(1, 480, 600), session(5, 540, 660)))
    private val exam = Exam(LocalDate.parse("2027-02-03"), 540, 660, "ABC1001", 1, "Dewan 1 Bangunan Peperiksaan")

    @Test fun fromTheBreakToTheLastTeachingWeek() {
        val events = CalendarExport.events(tt, listOf(exam), LocalDate.parse("2026-11-30")) // the mid-semester break
        val classes = events.filter { !it.title.startsWith("Exam") }.map { it.date }
        assertTrue(classes.none { it < LocalDate.parse("2026-12-07") }) // none in the break
        assertFalse(LocalDate.parse("2026-12-25") in classes) // Christmas, a Friday
        assertFalse(LocalDate.parse("2027-01-01") in classes) // New Year's Day, a Friday
        assertEquals(LocalDate.parse("2027-01-15"), classes.max()) // semester I's last teaching Friday
        assertTrue(classes.none { it > LocalDate.parse("2027-01-15") }) // no class in revision or exam weeks
        assertEquals(6 + 4, classes.size) // six Mondays, four Fridays
        assertEquals(listOf(LocalDate.parse("2027-02-03")), events.filter { it.title.startsWith("Exam") }.map { it.date })
    }

    @Test fun pastExamsLeftOut() {
        val events = CalendarExport.events(tt, listOf(exam), LocalDate.parse("2027-02-04"))
        assertTrue(events.none { it.title.startsWith("Exam") })
    }
}
