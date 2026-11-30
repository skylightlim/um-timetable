package com.skylightlim.umtimetable

import android.content.ContentProviderOperation
import android.content.Context
import android.provider.CalendarContract
import org.json.JSONArray
import org.json.JSONObject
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

    /** The app's events: each one's id, and what it is ([Event.key]; null for one 1.14.0 added, which kept ids only). */
    private fun kept(c: Context): List<Pair<Long, String?>> = runCatching {
        JSONArray(uiPrefs(c).getString(IDS, "[]")).let { a ->
            (0 until a.length()).map { i -> a.optJSONObject(i)?.let { it.getLong("id") to it.getString("k") } ?: (a.getLong(i) to null) }
        }
    }.getOrDefault(emptyList())

    private fun ids(c: Context): List<Long> = kept(c).map { it.first }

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

    /** One event to add: when, what and where, and [key], what it is (a class of [ClassEdits.key] or an exam, on its day). */
    internal data class Event(val date: LocalDate, val start: Int, val end: Int, val title: String, val place: String, val note: String, val key: String)

    private fun key(s: Session, date: LocalDate) = "${ClassEdits.key(s)}@$date"

    /** The days of the class [s] from [from] on, to the semester's last week of teaching (or [WEEKS] weeks without UM's calendar). */
    internal fun days(s: Session, from: LocalDate): List<LocalDate> {
        val until = AcademicCalendar.semesterEnd(from) ?: from.plusWeeks(WEEKS)
        val first = from.plusDays(((s.day - from.dayOfWeek.value + 7) % 7).toLong())
        return generateSequence(first) { it.plusWeeks(1) }.takeWhile { !it.isAfter(until) }.filter { !dayOff(it) }.toList()
    }

    /**
     * The app's event of the class [s] on its first day from [from] on that has one, or null. Needs the calendar
     * permission. An event moved in the calendar is still found; one deleted there isn't.
     */
    fun find(c: Context, s: Session, from: LocalDate): Long? {
        val kept = kept(c)
        if (kept.isEmpty()) return null
        fun there(selection: String, vararg args: String): List<Long> = c.contentResolver.query(
            CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID),
            "${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events.DESCRIPTION} LIKE ? AND $selection", arrayOf("%${mark(c)}%", *args), null,
        )?.use { q -> buildList { while (q.moveToNext()) add(q.getLong(0)) } }.orEmpty()
        val old = kept.filter { it.second == null }.map { it.first }.toSet()
        for (date in days(s, from)) {
            val k = key(s, date)
            kept.firstOrNull { it.second == k }?.let { (id, _) -> there("${CalendarContract.Events._ID} = ?", "$id").firstOrNull()?.let { return it } }
            // One that 1.14.0 added: by its time and name.
            if (old.isEmpty()) continue
            val at = date.atStartOfDay(ZoneId.systemDefault()).plusMinutes(s.start.toLong()).toInstant().toEpochMilli()
            there("${CalendarContract.Events.DTSTART} = ? AND ${CalendarContract.Events.TITLE} = ?", "$at", title(s)).firstOrNull { it in old }?.let { return it }
        }
        return null
    }

    private fun title(s: Session) = "${s.course.name} · ${s.type}"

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
                out += Event(date, s.start, s.end, title(s), s.roomName ?: s.room, note, key(s, date))
            }
            date = date.plusDays(1)
        }
        for (e in exams.filter { !it.date.isBefore(today) }) {
            val course = tt.courses.firstOrNull { it.code == e.code }
            out += Event(e.date, e.start, e.end, "Exam · ${course?.name ?: e.code}", MayaImport.roomName(e.room), listOf(e.code, e.note).filter { it.isNotEmpty() }.joinToString(" · "), "exam|${e.code}@${e.date}")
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
        val kept = c.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops).mapIndexedNotNull { i, r ->
            r.uri?.lastPathSegment?.toLongOrNull()?.let { JSONObject().put("id", it).put("k", events[i].key) }
        }
        uiPrefs(c).edit().putString(IDS, JSONArray(kept).toString()).putLong(CALENDAR, calendar.id).apply()
        val exams = events.count { it.title.startsWith("Exam · ") }
        return (events.size - exams) to exams
    }
}
