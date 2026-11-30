package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** Which days Week shows: Monday to Friday, or in an exam week only the days with exams or plans (made-up exams). */
class WeekDaysTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun exam(date: String) = Exam(d(date), 540, 660, "ABC1001", 1, "Dewan 1 Bangunan Peperiksaan")

    /** UM's second exam week of Semester I 2026/27 (public calendar); a teaching week. */
    private val examMonday = d("2027-02-01")
    private val teachingMonday = d("2026-12-07")

    @Test fun teachingWeekIsMondayToFriday() {
        assertEquals(listOf(0, 1, 2, 3, 4), weekDays(teachingMonday, listOf(exam("2026-12-09")), emptyList()))
    }

    @Test fun examWeekShowsOnlyItsExamDaysSaturdayToo() {
        val exams = listOf(exam("2027-02-02"), exam("2027-02-04"), exam("2027-02-06"), exam("2027-02-04"))
        assertEquals(listOf(1, 3, 5), weekDays(examMonday, exams, emptyList()))
    }

    @Test fun aPlanKeepsItsDay() {
        val plan = Plan("p", d("2027-02-01"), 600, 660, "Revise", 0)
        assertEquals(listOf(0, 1), weekDays(examMonday, listOf(exam("2027-02-02")), listOf(plan)))
    }

    @Test fun examWeekWithNothingIsMondayToFriday() {
        assertEquals(listOf(0, 1, 2, 3, 4), weekDays(examMonday, emptyList(), emptyList()))
    }
}
