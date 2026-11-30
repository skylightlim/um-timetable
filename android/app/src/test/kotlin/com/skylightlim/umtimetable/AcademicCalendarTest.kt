package com.skylightlim.umtimetable

import com.skylightlim.umtimetable.AcademicCalendar.Kind
import com.skylightlim.umtimetable.AcademicCalendar.Week
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Weeks of the semester from UM's 2026/2027 calendar (Senate amendment, 22 July 2026). */
class AcademicCalendarTest {
    private fun week(date: String) = AcademicCalendar.week(LocalDate.parse(date))

    @Test fun semesterOne() {
        assertNull(week("2026-10-04")) // Sunday, orientation week
        assertEquals(Week(Kind.TEACHING, 1, 14), week("2026-10-05"))
        assertEquals(Week(Kind.TEACHING, 2, 14), week("2026-10-13"))
        assertEquals(Week(Kind.TEACHING, 2, 14), week("2026-10-18")) // Sunday ends the week
        assertEquals(Week(Kind.TEACHING, 8, 14), week("2026-11-27"))
        assertEquals(Week(Kind.BREAK), week("2026-12-02"))
        assertEquals(Week(Kind.TEACHING, 9, 14), week("2026-12-07")) // the break isn't a teaching week
        assertEquals(Week(Kind.TEACHING, 14, 14), week("2027-01-15"))
        assertEquals(Week(Kind.REVISION), week("2027-01-20"))
        assertEquals(Week(Kind.EXAMS), week("2027-02-04"))
        assertEquals(Week(Kind.BETWEEN), week("2027-02-08")) // the semester break
        assertEquals(Week(Kind.BETWEEN), week("2027-02-28"))
    }

    @Test fun semesterEnd() {
        fun d(s: String): LocalDate = LocalDate.parse(s)
        assertEquals(d("2027-02-07"), AcademicCalendar.semesterEnd(d("2026-10-20"))) // semester I's exams end
        assertEquals(d("2027-02-07"), AcademicCalendar.semesterEnd(d("2027-02-07")))
        assertEquals(d("2027-07-04"), AcademicCalendar.semesterEnd(d("2027-02-10"))) // between semesters: the next one's
        assertEquals(d("2027-09-12"), AcademicCalendar.semesterEnd(d("2027-08-01")))
        assertNull(AcademicCalendar.semesterEnd(d("2027-10-01")))
    }

    @Test fun semesterTwoAndSpecial() {
        assertEquals(Week(Kind.TEACHING, 1, 14), week("2027-03-01"))
        assertEquals(Week(Kind.BREAK), week("2027-04-21"))
        assertEquals(Week(Kind.TEACHING, 8, 14), week("2027-04-26"))
        assertEquals(Week(Kind.TEACHING, 1, 7), week("2027-07-19"))
        assertEquals(Week(Kind.EXAMS), week("2027-09-10"))
        assertNull(week("2027-10-04"))
        assertEquals(Week(Kind.BETWEEN), week("2027-07-07")) // between semester II and the special one
        assertNull(week("2026-09-28")) // before the calendar's first semester
    }

    @Test fun staleTimetable() {
        fun d(s: String): LocalDate = LocalDate.parse(s)
        // Got in semester I: still this semester's through its exams and most of the break.
        assertFalse(AcademicCalendar.stale(d("2026-10-10"), d("2026-12-01")))
        assertFalse(AcademicCalendar.stale(d("2026-10-10"), d("2027-02-10")))
        // Two weeks before semester II starts (1 Mar 2027), and through it, until got again.
        assertTrue(AcademicCalendar.stale(d("2026-10-10"), d("2027-02-15")))
        assertTrue(AcademicCalendar.stale(d("2026-10-10"), d("2027-04-01")))
        assertFalse(AcademicCalendar.stale(d("2027-02-20"), d("2027-04-01")))
        // The special semester asks for nothing (few students have one); after the calendar, nothing.
        assertFalse(AcademicCalendar.stale(d("2027-03-10"), d("2027-07-20")))
        assertFalse(AcademicCalendar.stale(d("2027-03-10"), d("2027-10-20")))
    }

    @Test fun coversItsOwnSemesterOnly() {
        fun d(s: String): LocalDate = LocalDate.parse(s)
        // Got before or in semester I: its classes, not semester II's.
        assertTrue(AcademicCalendar.covers(d("2026-09-20"), d("2026-12-07")))
        assertTrue(AcademicCalendar.covers(d("2026-10-10"), d("2027-02-07")))
        assertFalse(AcademicCalendar.covers(d("2026-10-10"), d("2027-03-01")))
        // Got in the break after it: semester II's, not the special semester's.
        assertTrue(AcademicCalendar.covers(d("2027-02-20"), d("2027-03-01")))
        assertFalse(AcademicCalendar.covers(d("2027-02-20"), d("2027-07-19")))
        // After the calendar's last semester, nothing is known: shown as it is.
        assertTrue(AcademicCalendar.covers(d("2027-10-01"), d("2027-10-20")))
    }
}
