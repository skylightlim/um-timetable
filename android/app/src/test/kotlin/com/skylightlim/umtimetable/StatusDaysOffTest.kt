package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The class in progress or the next one (the widget's card) passes over holidays and UM's weeks without classes (a made-up timetable). */
class StatusDaysOffTest {
    private val course = Course("ABC1001", "Made-up Course", "Made-up", 1, 0)
    private fun session(day: Int, start: Int, end: Int) = Session(day, start, end, "Lecture", "DK1", null, course)

    /** Classes on Monday, Tuesday and Friday. */
    private val tt = Timetable(listOf(session(1, 480, 600), session(2, 660, 780), session(5, 540, 660)))

    @Test fun withoutDaysOffNothingChanges() {
        val st = tt.status(Now(1, 500f))!! // Monday 08:20
        assertEquals(Phase.IN_CLASS, st.phase)
        assertEquals(1, st.session.day)
    }

    @Test fun aWeekOffIsPassedOver() {
        // Monday 08:20 of a week off: no class in progress, the next is next Monday's.
        val st = tt.status(Now(1, 500f)) { it in 0..6 }!!
        assertEquals(Phase.NEXT_LATER, st.phase)
        assertEquals(7, st.daysAhead)
        assertEquals(1, st.session.day)
        assertEquals(0, st.classesLeftToday)
    }

    @Test fun aHolidayTomorrowIsPassedOver() {
        // Monday 20:00, Tuesday a holiday: Friday's class is next.
        val st = tt.status(Now(1, 1200f)) { it == 1 }!!
        assertEquals(4, st.daysAhead)
        assertEquals(5, st.session.day)
    }

    @Test fun revisionAndExamsTogether() {
        // Friday 20:00 before three weeks without classes: the Monday after them.
        val st = tt.status(Now(5, 1200f)) { it in 3..23 }!!
        assertEquals(24, st.daysAhead)
        assertEquals(1, st.session.day)
    }

    @Test fun umCalendarDaysOff() {
        // Semester I 2026/27: the mid-semester break is 30 Nov – 6 Dec 2026.
        assertTrue(dayOff(LocalDate.parse("2026-11-30")))
        assertTrue(dayOff(LocalDate.parse("2026-12-04")))
        assertFalse(dayOff(LocalDate.parse("2026-11-27")))
        assertFalse(dayOff(LocalDate.parse("2026-12-07")))
    }
}
