package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** The exam countdown widget's next exam and how it words the time left (made-up exams). */
class ExamCountdownTest {
    private fun exam(date: String, start: Int, end: Int, code: String) = Exam(LocalDate.parse(date), start, end, code, 1, "Dewan 1 Bangunan Peperiksaan")

    private val exams = listOf(exam("2030-01-07", 540, 660, "ABC1001"), exam("2030-01-09", 870, 990, "ABC1002"))

    @Test fun countdownWords() {
        assertEquals(Countdown(12, "days", "4 h 20 min"), Countdown.of(12 * 1440 + 260))
        assertEquals(Countdown(1, "day", null), Countdown.of(1440))
        assertEquals(Countdown(3, "hours", "20 min"), Countdown.of(200))
        assertEquals(Countdown(1, "hour", null), Countdown.of(60))
        assertEquals(Countdown(35, "min", null), Countdown.of(35))
        assertEquals(Countdown(1, "hour left", "20 min"), Countdown.of(80, left = true))
        assertEquals(Countdown(0, "min", null), Countdown.of(-3))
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
