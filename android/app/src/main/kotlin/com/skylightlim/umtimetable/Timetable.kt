package com.skylightlim.umtimetable

import android.content.Context
import android.graphics.Color
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import kotlin.math.ceil

val DAY_NAMES = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
val DAY_SHORT = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/**
 * [registered]: Spectrum's occurrence, when the user chose another ([occ]) in Settings; else 0.
 * [form]: the short name the user gave it ([ShortForms]), which Week shows instead of [name]; [short] is the data's own.
 */
data class Course(val code: String, val name: String, val short: String, val occ: Int, val color: Int, val registered: Int = 0, val form: String? = null)

/**
 * The short names the user gave their courses, by code ("FOP"). Kept apart from the timetable, so getting
 * it again from TimeEdit doesn't lose them.
 */
object ShortForms {
    /** About what fits a block's width on Week, with the system's usual font size, in two lines. */
    const val MAX = 12
    private const val KEY = "shortForms"

    fun all(c: Context): JSONObject = runCatching { JSONObject(uiPrefs(c).getString(KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    /** Gives [code] the short name [typed]; blank takes it away. */
    fun set(c: Context, code: String, typed: String) {
        val forms = all(c)
        val form = clean(typed)
        if (form.isEmpty()) forms.remove(code) else forms.put(code, form)
        uiPrefs(c).edit().putString(KEY, forms.toString()).apply()
        Timetable.forget()
    }

    /** What's typed, as it's kept: one line, single spaces, no longer than [MAX]. */
    fun clean(typed: String): String = typed.trim().replace(Regex("""\s+"""), " ").take(MAX).trim()

    /** A name's initials, to suggest: "Fundamentals of Programming" → "FOP", "Computing Mathematics I" → "CMI". */
    fun suggest(name: String): String =
        name.split(Regex("""[\s/&-]+""")).filter { it.isNotEmpty() }.joinToString("") { it.take(1).uppercase() }.take(MAX)
}

/** One weekly class. [day] is 1 = Monday … 5 = Friday; [start] and [end] are minutes after midnight. */
data class Session(
    val day: Int,
    val start: Int,
    val end: Int,
    val type: String,
    val room: String,
    val lecturer: String?,
    val course: Course,
    /** MAYA's full room name ("Dewan Kuliah 5 H11") when it differs from [room]. */
    val roomName: String? = null,
    /** The class as TimeEdit gave it, when the user changed it ([ClassEdits]); null when it's as given. */
    val origin: Session? = null,
) {
    val isTutorial get() = type == "Tutorial"
}

/** A moment in the week: [dow] is 0 = Sunday … 6 = Saturday, [min] is minutes after midnight. */
data class Now(val dow: Int, val min: Float) {
    companion object {
        fun current(): Now {
            val c = Calendar.getInstance()
            return Now(
                c.get(Calendar.DAY_OF_WEEK) - 1,
                c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) + c.get(Calendar.SECOND) / 60f,
            )
        }
    }
}

enum class Phase { IN_CLASS, NEXT_TODAY, NEXT_LATER }

data class Status(
    val phase: Phase,
    /** The class in progress, or the next one to go to. */
    val session: Session,
    /** Minutes until [session] ends (in class) or starts (otherwise). */
    val minutesAway: Int,
    /** How far through the class we are, 0–1. Only meaningful in class. */
    val progress: Float,
    /** For [Phase.NEXT_LATER]: how many days ahead [session] is. */
    val daysAhead: Int,
    val isWeekday: Boolean,
    /** Classes today that haven't finished, including the one in progress. */
    val classesLeftToday: Int,
    val minutesLeftToday: Int,
)

/**
 * [courses] keeps the order of the data's course list. [term] labels
 * the semester the classes belong to, e.g. "Sem 1 2026/27"; the MAYA import sets it. [registered]: the
 * classes of Spectrum's occurrence of each course the user chose another occurrence of (see [attendance]).
 */
class Timetable(
    val sessions: List<Session>,
    val courses: List<Course> = sessions.map { it.course }.distinct(),
    val term: String? = null,
    val registered: List<Session> = emptyList(),
) {

    fun day(d: Int): List<Session> = sessions.filter { it.day == d }.sortedBy { it.start }

    /**
     * The classes the user's attendance is taken at. A course whose occurrence the user changed in
     * Settings is still theirs in Spectrum's occurrence, whose attendance sessions belong to that
     * occurrence's classes: those ([registered], from TimeEdit) stand in for the chosen ones, or, before
     * TimeEdit has given them, the chosen classes with Spectrum's occurrence number.
     */
    val attendance: List<Session> by lazy {
        sessions.filter { s -> registered.none { it.course.code == s.course.code } }
            .map { s -> if (s.course.registered > 0) s.copy(course = s.course.copy(occ = s.course.registered)) else s } + registered
    }

    fun attendanceDay(d: Int): List<Session> = attendance.filter { it.day == d }.sortedBy { it.start }

    /**
     * This timetable with the user's changes ([ClassEdits.all]): courses renamed and given another colour
     * slot (in the import palette, which [recolored] then takes to the theme's), classes moved or retold,
     * and those the user deleted left out. A changed class keeps what it was as its [Session.origin]. Spectrum's occurrence's classes
     * ([registered]) take the course's changes only: they're for attendance, never shown.
     */
    fun withEdits(edits: JSONObject): Timetable {
        val courseEdits = edits.optJSONObject("courses")
        val classEdits = edits.optJSONObject("classes")
        if ((courseEdits?.length() ?: 0) == 0 && (classEdits?.length() ?: 0) == 0) return this
        val palette = MayaImport.COLORS
        fun edited(c: Course): Course {
            val e = courseEdits?.optJSONObject(c.code) ?: return c
            val name = e.optString(ClassEdits.NAME).trim().takeIf { it.isNotEmpty() }
            val color = e.optInt(ClassEdits.SLOT, -1).takeIf { it in palette.indices }?.let { palette[it] } ?: c.color
            return c.copy(name = name ?: c.name, short = name ?: c.short, color = color)
        }
        fun edited(s: Session): Session {
            val e = classEdits?.optJSONObject(ClassEdits.key(s)) ?: return s.copy(course = edited(s.course))
            val start = e.optInt(ClassEdits.START, s.start)
            return s.copy(
                day = e.optInt(ClassEdits.DAY, s.day).coerceIn(1, 5),
                start = start,
                end = e.optInt(ClassEdits.END, s.end).coerceIn(start + 5, 24 * 60),
                type = e.optString(ClassEdits.TYPE).trim().ifEmpty { s.type },
                // A room typed in has no MAYA long name.
                room = if (e.has(ClassEdits.ROOM)) e.getString(ClassEdits.ROOM).trim().ifEmpty { s.room } else s.room,
                roomName = if (e.has(ClassEdits.ROOM)) null else s.roomName,
                lecturer = if (e.has(ClassEdits.LECTURER)) e.getString(ClassEdits.LECTURER).trim().ifEmpty { null } else s.lecturer,
                course = edited(s.course),
                origin = s,
            )
        }
        val kept = sessions.filterNot { classEdits?.optJSONObject(ClassEdits.key(it))?.optBoolean(ClassEdits.GONE) == true }
        return Timetable(kept.map(::edited), courses.map(::edited), term, registered.map { it.copy(course = edited(it.course)) })
    }

    /** This timetable with each course in [forms] (code to short name) carrying its short name. */
    fun withForms(forms: Map<String, String>): Timetable {
        if (forms.isEmpty()) return this
        fun named(c: Course) = forms[c.code]?.let { c.copy(form = it) } ?: c
        fun named(s: Session) = s.copy(course = named(s.course))
        return Timetable(sessions.map(::named), courses.map(::named), term, registered.map(::named))
    }

    /**
     * This timetable with each course in [scheme]'s colour for its slot: the place of its colour in the
     * import palette, or else its place in the list. Gold keeps the colours as imported.
     */
    fun recolored(scheme: Scheme): Timetable {
        val palette = scheme.courses ?: return this
        val defaults = MayaImport.COLORS
        val now = courses.withIndex().associate { (i, c) -> c to c.copy(color = palette[(defaults.indexOf(c.color).takeIf { it >= 0 } ?: i) % palette.size]) }
        val byCode = now.values.associateBy { it.code }
        return Timetable(
            sessions.map { s -> s.copy(course = now[s.course] ?: s.course) }, courses.map { now.getValue(it) }, term,
            registered.map { s -> s.copy(course = s.course.copy(color = byCode[s.course.code]?.color ?: s.course.color)) },
        )
    }

    /**
     * [off]: whether the day so many days from today has no classes (a holiday, or a week of UM's calendar
     * without them, as [dayOff] says); its classes are passed over. Null only when the timetable has no
     * classes at all, or none in the next six weeks of days.
     */
    fun status(now: Now, off: (daysFromToday: Int) -> Boolean = { false }): Status? {
        val isWeekday = now.dow in 1..5
        val today = if (isWeekday && !off(0)) day(now.dow) else emptyList()
        val left = today.filter { it.end > now.min }
        val minsLeft = ceil(left.sumOf { (it.end - maxOf(it.start.toFloat(), now.min)).toDouble() }).toInt()
        val current = today.firstOrNull { it.start <= now.min && now.min < it.end }
        val next = today.firstOrNull { it.start > now.min }
        return when {
            current != null -> Status(
                Phase.IN_CLASS, current, ceil(current.end - now.min).toInt(),
                (now.min - current.start) / (current.end - current.start), 0, isWeekday, left.size, minsLeft,
            )
            next != null -> Status(
                Phase.NEXT_TODAY, next, ceil(next.start - now.min).toInt(), 0f, 0, isWeekday, left.size, minsLeft,
            )
            else -> {
                // The next weekday that has classes; a free day or a day off in between is skipped (UM's revision
                // and exam weeks run three weeks together).
                val ahead = (1..42).firstOrNull { k -> (now.dow + k) % 7 in 1..5 && !off(k) && day((now.dow + k) % 7).isNotEmpty() } ?: return null
                val first = day((now.dow + ahead) % 7).first()
                Status(
                    Phase.NEXT_LATER, first, ceil(ahead * 1440 + first.start - now.min).toInt(),
                    0f, ahead, isWeekday, 0, 0,
                )
            }
        }
    }

    companion object {
        /** The timetable as last loaded, in the theme it was coloured for. */
        @Volatile private var cached: Pair<Scheme, Timetable>? = null
        private const val LOCAL = "timetable.json"

        /** The app's timetable as saved by the MAYA import (and TimeEdit's lecturers), if there is one. */
        fun local(context: Context): String? = File(context.filesDir, LOCAL).takeIf { it.exists() }?.readText()

        /** The app's timetable is last semester's ([AcademicCalendar.stale]): got before the last one ended, a new one near. */
        fun stale(context: Context, today: java.time.LocalDate = java.time.LocalDate.now()): Boolean =
            got(context)?.let { AcademicCalendar.stale(it, today) } ?: false

        /** The app's timetable has [day]'s classes ([AcademicCalendar.covers]): not the next semester's, which has its own. */
        fun covers(context: Context, day: java.time.LocalDate): Boolean = got(context)?.let { AcademicCalendar.covers(it, day) } ?: true

        /** When the app's timetable was got, from its file's date (a sync leaves it alone); null before there's one. */
        private fun got(context: Context): java.time.LocalDate? = File(context.filesDir, LOCAL).takeIf { it.exists() }
            ?.let { java.time.Instant.ofEpochMilli(it.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }

        fun setLocal(context: Context, json: String?) {
            val file = File(context.filesDir, LOCAL)
            if (json == null) file.delete() else file.writeText(json)
            cached = null
        }

        /** The data behind [load]: the app's timetable, or an empty one before the first import. */
        fun json(context: Context): JSONObject =
            local(context)?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.has("sessions") }
                ?: JSONObject().put("courses", JSONObject()).put("sessions", org.json.JSONArray())

        fun load(context: Context): Timetable {
            val scheme = Scheme.load(context)
            cached?.takeIf { it.first == scheme }?.let { return it.second }
            val forms = ShortForms.all(context).let { f -> f.keys().asSequence().associateWith { f.getString(it) } }
            return runCatching { parse(json(context)) }.getOrElse { Timetable(emptyList()) }
                .withEdits(ClassEdits.all(context)).withForms(forms).recolored(scheme).also { cached = scheme to it }
        }

        /** What [load] gives changed without the file changing: the next load reads it afresh. */
        fun forget() { cached = null }

        /**
         * `{term, courses: {code: {name, short, occ, color, registered?}}, sessions: [{day, start, end, code, type,
         * room, roomName, lecturer}], registered?: [same as sessions]}`
         */
        fun parse(root: JSONObject): Timetable {
            val cj = root.getJSONObject("courses")
            val courses = cj.keys().asSequence().associateWith { code ->
                val c = cj.getJSONObject(code)
                Course(code, c.getString("name"), c.optString("short").ifBlank { c.getString("name") }, c.getInt("occ"), Color.parseColor(c.getString("color")), c.optInt("registered"))
            }
            fun session(s: JSONObject, course: Course) = Session(
                day = s.getInt("day"),
                start = toMinutes(s.getString("start")),
                end = toMinutes(s.getString("end")),
                type = s.getString("type"),
                room = s.getString("room"),
                lecturer = if (s.isNull("lecturer")) null else s.getString("lecturer"),
                course = course,
                roomName = s.optString("roomName").takeIf { it.isNotBlank() },
            )
            val sessions = root.getJSONArray("sessions").objects().map { session(it, courses.getValue(it.getString("code"))) }
            val registered = root.optJSONArray("registered")?.objects().orEmpty().mapNotNull { s ->
                courses[s.getString("code")]?.takeIf { it.registered > 0 }?.let { session(s, it.copy(occ = it.registered)) }
            }
            return Timetable(sessions, courses.values.filter { c -> sessions.any { it.course == c } }, root.optString("term").takeIf { it.isNotBlank() }, registered)
        }

        private fun toMinutes(t: String) = t.split(":").let { it[0].toInt() * 60 + it[1].toInt() }
    }
}

fun clockText(min: Int) = "%02d:%02d".format(min / 60, min % 60)

fun durationText(min: Int): String {
    val d = min / 1440
    val h = min % 1440 / 60
    val m = min % 60
    return when {
        d > 0 -> if (h > 0) "$d d $h h" else "$d d"
        h > 0 -> if (m > 0) "$h h $m min" else "$h h"
        else -> "$m min"
    }
}
