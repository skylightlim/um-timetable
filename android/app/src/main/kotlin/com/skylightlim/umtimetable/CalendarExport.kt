package com.skylightlim.umtimetable

import android.content.ContentProviderOperation
import android.content.Context
import android.provider.CalendarContract
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneId

/**
 * The timetable and the exams in the phone's calendar (Google Calendar), one tap from Settings: each class on each
 * of its days from today to the semester's last week of teaching (no class on a public holiday or in a week of UM's
 * calendar without classes, [dayOff]), and each exam to come. The app keeps the events' ids, so Update replaces
 * them (after a new timetable, say) and Remove takes them out, never anyone else's ([mark]). [put] and [remove]
 * take a second or two: call them off the main thread.
 */
object CalendarExport {
    private const val IDS = "calendarEvents"
    private const val CALENDAR = "calendarId"
    /** Without UM's calendar for the dates ahead, this far at most. */
    private const val WEEKS = 16L

    /** A calendar the user can add to: its id, name and account. */
    data class Calendar(val id: Long, val name: String, val account: String, val google: Boolean, val primary: Boolean)

    private fun ids(c: Context): List<Long> = runCatching {
        JSONArray(uiPrefs(c).getString(IDS, "[]")).let { a -> (0 until a.length()).map { a.getLong(it) } }
    }.getOrDefault(emptyList())

    /** How many events the app has put in a calendar (0: none, or removed). */
    fun added(c: Context) = ids(c).size

    /** The calendars the user can add events to, Google's first and each account's own first. */
    fun calendars(c: Context): List<Calendar> {
        val out = mutableListOf<Calendar>()
        c.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL),
            "${CalendarContract.Calendars.VISIBLE} = 1", null, null,
        )?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getInt(5) < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue
                out += Calendar(cur.getLong(0), cur.getString(1) ?: "", cur.getString(2) ?: "", cur.getString(3) == "com.google", cur.getInt(4) == 1)
            }
        }
        return out.sortedWith(compareByDescending<Calendar> { it.google }.thenByDescending { it.primary }.thenBy { it.account })
    }

    /** The calendar the events went in last time, if it's still there. */
    fun lastCalendar(c: Context): Calendar? = uiPrefs(c).getLong(CALENDAR, -1).let { id -> calendars(c).firstOrNull { it.id == id } }

    /** The last line of each event's notes, which says whose it is. */
    private fun mark(c: Context) = "Added by ${c.getString(R.string.app_name)}"

    /**
     * The app's events taken out of the calendar: how many. An id alone isn't enough: a phone whose calendars were
     * cleared and synced anew numbers its events afresh, so only one that says it's the app's goes. Throws if the
     * calendar refuses, the ids then kept for the next try.
     */
    fun remove(c: Context): Int {
        val ops = ArrayList(ids(c).map {
            ContentProviderOperation.newDelete(CalendarContract.Events.CONTENT_URI)
                .withSelection("${CalendarContract.Events._ID} = ? AND ${CalendarContract.Events.DESCRIPTION} LIKE ?", arrayOf(it.toString(), "%${mark(c)}%"))
                .build()
        })
        val gone = if (ops.isEmpty()) 0 else c.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops).sumOf { it.count ?: 0 }
        uiPrefs(c).edit().putString(IDS, "[]").apply()
        return gone
    }

    /** One event to add: when, what and where. */
    internal data class Event(val date: LocalDate, val start: Int, val end: Int, val title: String, val place: String, val note: String)

    /**
     * What goes in on [today]: each class on each of its days to the semester's last week of teaching (or [WEEKS]
     * weeks without UM's calendar), none on a day off; and each exam from today on.
     */
    internal fun events(tt: Timetable, exams: List<Exam>, today: LocalDate): List<Event> {
        val until = AcademicCalendar.semesterEnd(today) ?: today.plusWeeks(WEEKS)
        val out = mutableListOf<Event>()
        var date = today
        while (!date.isAfter(until)) {
            if (!dayOff(date)) for (s in tt.day(date.dayOfWeek.value % 7)) {
                val note = listOfNotNull("${s.course.code} · Occ ${s.course.occ}", s.lecturer).joinToString(" · ")
                out += Event(date, s.start, s.end, "${s.course.name} · ${s.type}", s.roomName ?: s.room, note)
            }
            date = date.plusDays(1)
        }
        for (e in exams.filter { !it.date.isBefore(today) }) {
            val course = tt.courses.firstOrNull { it.code == e.code }
            out += Event(e.date, e.start, e.end, "Exam · ${course?.name ?: e.code}", MayaImport.roomName(e.room), listOf(e.code, e.note).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        return out
    }

    /** The app's events replaced by today's ([events]) in calendar [calendar]: how many classes and exams went in. */
    fun put(c: Context, calendar: Calendar): Pair<Int, Int> {
        remove(c)
        val tt = Timetable.load(c)
        val events = events(tt, Exams.all(c), LocalDate.now())
        val zone = ZoneId.systemDefault()
        val ops = ArrayList(events.map { e ->
            fun at(min: Int) = e.date.atStartOfDay(zone).plusMinutes(min.toLong()).toInstant().toEpochMilli()
            ContentProviderOperation.newInsert(CalendarContract.Events.CONTENT_URI)
                .withValue(CalendarContract.Events.CALENDAR_ID, calendar.id)
                .withValue(CalendarContract.Events.TITLE, e.title)
                .withValue(CalendarContract.Events.EVENT_LOCATION, e.place)
                .withValue(CalendarContract.Events.DESCRIPTION, "${e.note}\n${mark(c)}")
                .withValue(CalendarContract.Events.DTSTART, at(e.start))
                .withValue(CalendarContract.Events.DTEND, at(e.end))
                .withValue(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                .build()
        })
        val ids = c.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops).mapNotNull { it.uri?.lastPathSegment?.toLongOrNull() }
        uiPrefs(c).edit().putString(IDS, JSONArray(ids).toString()).putLong(CALENDAR, calendar.id).apply()
        val exams = events.count { it.title.startsWith("Exam · ") }
        return (events.size - exams) to exams
    }
}
