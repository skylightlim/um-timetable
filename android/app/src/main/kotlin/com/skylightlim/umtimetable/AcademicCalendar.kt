package com.skylightlim.umtimetable

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * UM's bachelor-degree academic calendar, to say which week of the semester a week is. From the
 * 2026/2027 calendar as amended by the Senate on 22 July 2026 (aasd.um.edu.my, "Attachment D
 * Academic Calendar Bachelor Degree 2026-2027 Academic Session_July 2026.pdf"). Add the next
 * session's calendar when UM publishes it; outside these dates a week has no semester week.
 */
object AcademicCalendar {
    enum class Kind { TEACHING, BREAK, REVISION, EXAMS, BETWEEN }

    /**
     * A week of the semester: teaching week [n] of [of], or the mid-semester break, revision or exams; or
     * [Kind.BETWEEN], between one semester's exams and the next semester.
     */
    data class Week(val kind: Kind, val n: Int = 0, val of: Int = 0)

    private class Period(val kind: Kind, val start: LocalDate, val weeks: Int)

    private fun p(kind: Kind, start: String, weeks: Int) = Period(kind, LocalDate.parse(start), weeks)

    /** Each semester's weeks; the special semester is the last of a session, and few students have one. */
    private val SEMESTERS = listOf(
        // Semester I 2026/2027
        listOf(
            p(Kind.TEACHING, "2026-10-05", 8), p(Kind.BREAK, "2026-11-30", 1), p(Kind.TEACHING, "2026-12-07", 6),
            p(Kind.REVISION, "2027-01-18", 1), p(Kind.EXAMS, "2027-01-25", 2),
        ),
        // Semester II 2026/2027
        listOf(
            p(Kind.TEACHING, "2027-03-01", 7), p(Kind.BREAK, "2027-04-19", 1), p(Kind.TEACHING, "2027-04-26", 7),
            p(Kind.REVISION, "2027-06-14", 1), p(Kind.EXAMS, "2027-06-21", 2),
        ),
        // Special semester 2026/2027
        listOf(p(Kind.TEACHING, "2027-07-19", 7), p(Kind.EXAMS, "2027-09-06", 1)),
    )

    /**
     * The last day of the semester [date] falls in (its exams' last Sunday), or of the next one when
     * [date] falls between two; null after the calendar's last semester.
     */
    fun semesterEnd(date: LocalDate): LocalDate? =
        SEMESTERS.map { it.last().let { end -> end.start.plusWeeks(end.weeks.toLong()).minusDays(1) } }.firstOrNull { it >= date }

    private fun start(semester: List<Period>) = semester.first().start
    private fun end(semester: List<Period>) = semester.last().let { it.start.plusWeeks(it.weeks.toLong()).minusDays(1) }

    /**
     * When the main semester (Semester I or II, not a special one) that [date] is in or before starts, and when
     * the one before it ended, or null after the calendar's last, or before its first has had one before it.
     */
    fun mainSemester(date: LocalDate): Pair<LocalDate, LocalDate>? {
        val main = SEMESTERS.indices.filter { (it + 1) % 3 != 0 } // each session: I, II, special
        val i = main.firstOrNull { end(SEMESTERS[it]) >= date } ?: return null
        if (i == 0) return null
        return start(SEMESTERS[i]) to end(SEMESTERS[i - 1])
    }

    /**
     * A timetable got on [got] is last semester's on [today]: a main semester starts within two weeks of [today] (or
     * has), and [got] was before the one before it ended. Until then a timetable stays this semester's, even
     * through its break; UM's next one is in TimeEdit some time before its first week.
     */
    fun stale(got: LocalDate, today: LocalDate): Boolean {
        val (start, before) = mainSemester(today) ?: return false
        return today >= start.minusDays(14) && got <= before
    }

    /** A timetable got on [got] has [day]'s classes: it's of the semester [got] is in or before, and [day] is no later. */
    fun covers(got: LocalDate, day: LocalDate): Boolean = semesterEnd(got)?.let { day <= it } ?: true

    /** The semester week [date] falls in, between two semesters [Kind.BETWEEN], or null outside the calendar's semesters. */
    fun week(date: LocalDate): Week? {
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        for ((i, semester) in SEMESTERS.withIndex()) {
            if (i > 0 && monday > end(SEMESTERS[i - 1]) && monday < start(semester)) return Week(Kind.BETWEEN)
            val total = semester.filter { it.kind == Kind.TEACHING }.sumOf { it.weeks }
            var taught = 0
            for (period in semester) {
                val k = ChronoUnit.WEEKS.between(period.start, monday)
                if (k in 0 until period.weeks) {
                    return if (period.kind == Kind.TEACHING) Week(Kind.TEACHING, taught + k.toInt() + 1, total) else Week(period.kind)
                }
                if (period.kind == Kind.TEACHING) taught += period.weeks
            }
        }
        return null
    }
}
