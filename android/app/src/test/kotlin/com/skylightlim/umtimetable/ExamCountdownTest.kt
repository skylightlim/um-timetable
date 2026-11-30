package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** The exam countdown widget's next exam and how it words the time left, in each unit a tap moves to (made-up exams). */
class ExamCountdownTest {
    private fun exam(date: String, start: Int, end: Int, code: String) = Exam(LocalDate.parse(date), start, end, code, 1, "Dewan 1 Bangunan Peperiksaan")

    private val exams = listOf(exam("2030-01-07", 540, 660, "ABC1001"), exam("2030-01-09", 870, 990, "ABC1002"))

    private fun min(m: Long) = m * 60

    @Test fun days() {
        assertEquals(Countdown("12", "days", "4 h 20 min"), Countdown.of(min(12 * 1440 + 260)))
        assertEquals(Countdown("1", "day", null), Countdown.of(min(1440)))
        assertEquals(Countdown("3", "hours", "20 min"), Countdown.of(min(200)))
        assertEquals(Countdown("1", "hour", null), Countdown.of(min(60)))
        assertEquals(Countdown("35", "min", null), Countdown.of(min(35)))
        // Part of a minute counts as a minute, as it always has.
        assertEquals(Countdown("35", "min", null), Countdown.of(min(34) + 1))
        assertEquals(Countdown("1", "hour left", "20 min"), Countdown.of(min(80), left = true))
        assertEquals(Countdown("0", "min", null), Countdown.of(-3))
    }

    @Test fun otherUnits() {
        val t = min(40 * 1440 + 6 * 60 + 30) // 40 days 6 h 30 min
        assertEquals(Countdown("1.3", "months", null), Countdown.of(t, unit = CountUnit.MONTHS))
        assertEquals(Countdown("0.11", "years", null), Countdown.of(t, unit = CountUnit.YEARS))
        assertEquals(Countdown("57,990", "minutes", null), Countdown.of(t, unit = CountUnit.MINUTES))
        assertEquals(Countdown("3,479,400", "seconds", null), Countdown.of(t, unit = CountUnit.SECONDS))
        assertEquals(Countdown("3,479,399", "seconds left", null), Countdown.of(t - 1, left = true, unit = CountUnit.SECONDS))
    }

    @Test fun tooSmallForMonthsOrYears() {
        // Under about three days, months and years would say 0.0: the next unit that says more.
        assertEquals(Countdown("120", "minutes", null), Countdown.of(min(120), unit = CountUnit.MONTHS))
        assertEquals(Countdown("2,880", "minutes", null), Countdown.of(min(2 * 1440), unit = CountUnit.YEARS))
        assertEquals("months", Countdown.of(min(4 * 1440), unit = CountUnit.MONTHS).unit)
    }

    @Test fun unitsGoRound() {
        val seen = generateSequence(CountUnit.DAYS) { it.next() }.take(6).toList()
        assertEquals(listOf(CountUnit.DAYS, CountUnit.MONTHS, CountUnit.YEARS, CountUnit.MINUTES, CountUnit.SECONDS, CountUnit.DAYS), seen)
    }

    @Test fun nextExam() {
        assertEquals("ABC1001", Exams.next(exams, LocalDateTime.parse("2030-01-01T10:00"))?.code)
        // In progress: still this one, until it ends.
        assertEquals("ABC1001", Exams.next(exams, LocalDateTime.parse("2030-01-07T10:59"))?.code)
        assertEquals("ABC1002", Exams.next(exams, LocalDateTime.parse("2030-01-07T11:00"))?.code)
        assertNull(Exams.next(exams, LocalDateTime.parse("2030-01-09T16:30")))
        assertNull(Exams.next(emptyList(), LocalDateTime.parse("2030-01-01T10:00")))
    }
}
