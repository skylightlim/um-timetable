package com.skylightlim.umtimetable

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.style.URLSpan
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What a long press on a deadline or an announcement sends out of the app: to Android's share sheet, or to Google
 * Calendar's new event, filled in, for the user to change and save (no calendar permission needed). Also a class's
 * event, new or in the calendar already ([CalendarExport]), from its sheet.
 */
object SendOut {
    private const val GOOGLE = "com.google.android.calendar"
    private val WHEN = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.ENGLISH)

    /** "Tue 5 Mar 2030, 23:59". */
    internal fun whenText(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(ms).atZone(zone).format(WHEN)

    /** A deadline to share: its name, its course, when it's due, and its page on Spectrum. */
    internal fun dueText(name: String, course: String, due: Long, url: String, zone: ZoneId = ZoneId.systemDefault()): String =
        listOf(name, course, "Due ${whenText(due, zone)}", url).filter { it.isNotBlank() }.joinToString("\n")

    /** A course as shared: "ABC1001 Made-up Course", or whichever of the two there is. */
    internal fun courseText(code: String, name: String) = listOf(code, name).filter { it.isNotBlank() }.joinToString(" ")

    fun shareDue(c: Context, item: JSONObject, course: String) =
        share(c, item.optString("name"), dueText(item.optString("name"), courseText(item.optString("code"), course), item.getLong("due"), item.optString("url")))

    /** A deadline in the calendar: the half hour up to it, so it isn't taken for something that starts then. */
    fun addDue(c: Context, item: JSONObject, course: String) {
        val due = item.getLong("due")
        newEvent(c, "Due: ${item.optString("name")}", due - 30 * 60_000L, due, "",
            listOf(courseText(item.optString("code"), course), item.optString("url")).filter { it.isNotBlank() }.joinToString("\n"))
    }

    fun shareNews(c: Context, a: JSONObject, course: String) = share(c, a.optString("subject"), newsText(a, course))

    /** An announcement in the calendar: what it says, at a time for the user to choose (it has none of its own). */
    fun addNews(c: Context, a: JSONObject, course: String) =
        newEvent(c, listOf(a.optString("code"), a.optString("subject")).filter { it.isNotBlank() }.joinToString(" · "), null, null, "", newsText(a, course))

    /** An announcement as plain text: its subject, who posted it where and when, what it says, and its page on Spectrum. */
    private fun newsText(a: JSONObject, course: String): String = listOf(
        a.optString("subject"),
        listOf(a.optString("author").trim().trimEnd('.'), courseText(a.optString("code"), course), whenText(a.getLong("time"))).filter { it.isNotBlank() }.joinToString(" · "),
        "",
        body(a.optString("html")),
        "",
        "${Spectrum.SITE}/mod/forum/discuss.php?d=${a.getInt("id")}",
    ).joinToString("\n").replace(Regex("\n{3,}"), "\n\n")

    /** A post's HTML as plain text, its links' addresses after their words; never a sign-in token. */
    private fun body(html: String): String {
        val text = SpannableStringBuilder(Html.fromHtml(SpectrumHtml.prepare(html).replace(RichText.DROP, ""), Html.FROM_HTML_MODE_COMPACT))
        for (span in text.getSpans(0, text.length, URLSpan::class.java).sortedByDescending { text.getSpanEnd(it) }) {
            val url = span.url.orEmpty()
            // A file of Spectrum's opens only for the app's own sign-in; the announcement's page has it.
            if (!url.startsWith("http") || "pluginfile.php" in url) continue
            if (text.substring(text.getSpanStart(span), text.getSpanEnd(span)).trim() != url) text.insert(text.getSpanEnd(span), " ($url)")
        }
        return Feedback.scrub(text.toString().replace('￼', ' ').lines().joinToString("\n") { it.trim() }.trim().take(20_000))
    }

    /** Android's share sheet with [text]. */
    private fun share(c: Context, title: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TITLE, title).putExtra(Intent.EXTRA_TEXT, text)
        c.startActivity(Intent.createChooser(send, null))
    }

    /**
     * A class's event, [s] on [date] or its next date in the calendar: the one the app put there
     * ([CalendarExport.find], when it has the calendar permission), to edit; else a new one to add.
     */
    fun editClass(c: Context, s: Session, date: LocalDate) {
        val id = runCatching { CalendarExport.find(c, s, date) }.getOrNull() ?: return addClass(c, s, date)
        open(c, Intent(Intent.ACTION_EDIT, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)))
    }

    /** A new event of the class [s], from its first day from [date] on, every week to the semester's last week of teaching. */
    fun addClass(c: Context, s: Session, date: LocalDate) {
        val zone = ZoneId.systemDefault()
        val days = CalendarExport.days(s, maxOf(date, LocalDate.now()))
        val first = days.firstOrNull() ?: date
        fun at(min: Int) = first.atStartOfDay(zone).plusMinutes(min.toLong()).toInstant().toEpochMilli()
        val note = listOfNotNull("${s.course.code} · Occ ${s.course.occ}", s.lecturer).joinToString(" · ")
        newEvent(c, "${s.course.name} · ${s.type}", at(s.start), at(s.end), s.roomName ?: s.room, note, days.lastOrNull()?.takeIf { it > first }?.let { weekly(it, zone) })
    }

    /** Every week, the last time on [last] (an RRULE's end is in UTC). */
    internal fun weekly(last: LocalDate, zone: ZoneId): String =
        "FREQ=WEEKLY;UNTIL=" + last.atTime(23, 59, 59).atZone(zone).withZoneSameInstant(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))

    /** Google Calendar's page for a new event, filled in; without a [begin] it opens at the calendar's own next hour. */
    private fun newEvent(c: Context, title: String, begin: Long?, end: Long?, place: String, note: String, rule: String? = null) {
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.Events.DESCRIPTION, note)
        if (place.isNotBlank()) i.putExtra(CalendarContract.Events.EVENT_LOCATION, place)
        if (begin != null) i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
        if (end != null) i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
        if (rule != null) i.putExtra(CalendarContract.Events.RRULE, rule)
        open(c, i)
    }

    /** Google Calendar if it's there, else the phone's calendar app. */
    private fun open(c: Context, intent: Intent) {
        for (i in listOf(Intent(intent).setPackage(GOOGLE), intent)) {
            try {
                c.startActivity(i)
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        android.widget.Toast.makeText(c, "No calendar app on this phone.", android.widget.Toast.LENGTH_LONG).show()
    }
}
