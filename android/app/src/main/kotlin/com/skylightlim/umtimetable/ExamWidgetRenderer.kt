package com.skylightlim.umtimetable

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.util.TypedValue.COMPLEX_UNIT_DIP
import android.view.View
import android.widget.RemoteViews
import com.skylightlim.umtimetable.WidgetRenderer.backTint
import com.skylightlim.umtimetable.WidgetRenderer.dp
import com.skylightlim.umtimetable.WidgetRenderer.picture
import com.skylightlim.umtimetable.WidgetRenderer.show
import com.skylightlim.umtimetable.WidgetRenderer.tint
import com.skylightlim.umtimetable.WidgetRenderer.wide
import java.time.Duration
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

/**
 * Time left as the exam countdown shows it: [number] large, then its [unit] and the [rest] beside it.
 * 12 · "days" · "4 h 20 min"; 3 · "hours" · "20 min"; 35 · "min". [left] counts down to an exam's end ("hours left").
 */
data class Countdown(val number: Int, val unit: String, val rest: String?) {
    companion object {
        fun of(minutes: Int, left: Boolean = false): Countdown {
            val m = minutes.coerceAtLeast(0)
            val tail = if (left) " left" else ""
            return when {
                m >= 1440 -> Countdown(m / 1440, (if (m / 1440 == 1) "day" else "days") + tail, (m % 1440).takeIf { it > 0 }?.let { durationText(it) })
                m >= 60 -> Countdown(m / 60, (if (m / 60 == 1) "hour" else "hours") + tail, (m % 60).takeIf { it > 0 }?.let { "$it min" })
                else -> Countdown(m, "min$tail", null)
            }
        }
    }
}

/**
 * Builds the exam countdown widget for one size: what it counts down to and when, the time left large, the exam
 * on a card in its course's colour (as Day's exam card), and, where there's room, the exams after it. In the app's
 * typefaces and the theme's colours, as [WidgetRenderer] draws the timetable widget. Before any exams are known,
 * or once they're over, it says where to get them.
 */
object ExamWidgetRenderer {

    // The layout's own sizes (res/layout/widget_exam.xml), in dp.
    private const val PAD = 14f
    private const val GAP = 12f
    private const val CARD_PAD_H = 12f
    private const val CARD_PAD_V = 11f

    /** The large number's sizes, largest first: the largest that leaves room for the card is used. */
    private val HERO = floatArrayOf(144f, 128f, 112f, 96f, 80f, 64f, 52f, 44f, 36f)
    /** Below this the number gives the card up rather than shrinking further. */
    private const val HERO_WITH_CARD = 52f
    /** A card narrower than this has no room for the hall beside the name: it goes in the small line. */
    private const val ROOM_BESIDE = 240f

    /** The widget at [widthDp] × [heightDp] at [at], with the user's [exams] (in order); [look] instead of the one chosen in Settings. */
    fun build(
        context: Context, timetable: Timetable, exams: List<Exam>, at: LocalDateTime, widthDp: Float, heightDp: Float,
        look: Look = Look.load(context),
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_exam)
        val k = WidgetRenderer.colors(context, look)
        val f = WidgetRenderer.faces(context)
        val inner = widthDp - 2 * PAD
        val tall = heightDp - 2 * PAD
        rv.backTint(android.R.id.background, k) { it.surface }
        // The exams are listed in Settings › Exams, which also gets them from MAYA.
        rv.setOnClickPendingIntent(android.R.id.background, Notify.openApp(context, "settings"))

        val next = Exams.next(exams, at)
        if (next == null) {
            val title = if (exams.isEmpty()) "No exams yet" else "All done"
            val note = if (exams.isEmpty()) "Settings › Exams gets them from MAYA" else "Settings › Exams gets the next ones from MAYA"
            rv.picture(context, R.id.x_label, k, "EXAMS", f.bold, 11f, inner, spacing = 0.12f) { it.accentText }
            rv.picture(context, R.id.x_big, k, title, f.sign, 30f, inner) { it.text }
            rv.picture(context, R.id.x_note, k, note, f.body, 13f, inner, lines = 3) { it.muted }
            rv.setContentDescription(android.R.id.background, "Exams: $title. $note.")
            return rv
        }

        val live = next.from <= at
        val minutes = ceil(Duration.between(at, if (live) next.until else next.from).seconds / 60.0).toInt()
        val left = Countdown.of(minutes, live)
        val ahead = ChronoUnit.DAYS.between(at.toLocalDate(), next.date).toInt()
        val whenText = when {
            live -> "until ${clockText(next.end)}"
            ahead == 0 -> "today"
            ahead == 1 -> "tomorrow"
            else -> WidgetRenderer.shortDate(next.date)
        }
        val label = rv.picture(context, R.id.x_label, k, if (live) "EXAM NOW" else "NEXT EXAM", f.bold, 11f, inner, spacing = 0.12f) { it.accentText }
        // When, in what room is left beside the label: shortened ("4 FEB", "11:00") or left out when it doesn't fit.
        val whenRoom = inner - label.wide(context) - 8f
        val whens = when {
            live -> listOf(whenText, clockText(next.end))
            ahead >= 2 -> listOf(whenText, "${next.date.dayOfMonth} ${next.date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}")
            else -> listOf(whenText)
        }
        whens.asSequence().map { WidgetRenderer.draw(context, it.uppercase(), f.bold, 11f, inner, spacing = 0.12f) }
            .firstOrNull { it.wide(context) <= whenRoom }?.let { rv.show(R.id.x_when, k, it) { p -> p.muted } }

        // The card, drawn first: the large number gets the height it leaves. A narrow card has the hall in its small
        // line rather than beside the name; a compact one keeps to a line each, without the note.
        val course = timetable.courses.firstOrNull { it.code == next.code }
        val name = course?.name ?: next.code
        val ink: (Palette) -> Int = if (course != null) { p -> p.ink } else { p -> p.accentInk }
        val cardInner = inner - 2 * CARD_PAD_H
        val narrow = cardInner < ROOM_BESIDE
        class Card(val title: Bitmap, val room: Bitmap?, val meta: Bitmap) {
            val height = 2 * CARD_PAD_V + maxOf(title.dp(context), room?.dp(context) ?: 0f) + 7f + meta.dp(context) + if (live) 13f else 0f
        }
        fun card(compact: Boolean): Card {
            val room = if (narrow) null else WidgetRenderer.draw(context, next.shortRoom, f.sign, 28f, cardInner * 0.45f)
            val nameRoom = cardInner - (room?.let { it.wide(context) + 8f } ?: 0f)
            val namePic = WidgetRenderer.draw(context, if (compact) fitName(context, course, name, 15f, nameRoom, f.semi) else name, f.semi, 15f, nameRoom, if (compact) 1 else 2)
            // A narrow compact card's line has room for the hall and the start only.
            val times = if (narrow && compact) clockText(next.start) else "${clockText(next.start)}–${clockText(next.end)}"
            val meta = listOf(if (narrow) next.shortRoom else next.code, times, if (compact) "" else next.note)
                .filter { it.isNotEmpty() }.joinToString(" · ")
            return Card(namePic, room, WidgetRenderer.draw(context, meta, f.mono, 11f, cardInner, if (compact) 1 else 2))
        }

        // The large number, its unit and the rest: the largest size that fits beside the label and above the card.
        val unitPic = WidgetRenderer.draw(context, left.unit.uppercase(), f.bold, 13f, inner, spacing = 0.12f)
        val restPic = left.rest?.let { WidgetRenderer.draw(context, it, f.body, 13f, inner) }
        val beside = 8f + maxOf(unitPic.wide(context), restPic?.wide(context) ?: 0f)
        val top = label.dp(context) + GAP
        fun hero(size: Float, room: Float): Bitmap? {
            val pic = WidgetRenderer.draw(context, left.number.toString(), f.sign, size, inner)
            return pic.takeIf { it.wide(context) + beside <= inner && maxOf(it.dp(context), unitPic.dp(context) + 6f + (restPic?.dp(context) ?: 0f)) <= room }
        }
        // The full card, else the compact one, with the number no smaller than HERO_WITH_CARD; else the number alone.
        var shown: Card? = null
        var big: Bitmap? = null
        for (c in sequenceOf(false, true).map { card(it) }) {
            big = HERO.asSequence().filter { it >= HERO_WITH_CARD }.mapNotNull { hero(it, tall - top - GAP - c.height) }.firstOrNull()
            if (big != null) { shown = c; break }
        }
        big = big ?: HERO.asSequence().mapNotNull { hero(it, tall - top) }.firstOrNull()
            ?: WidgetRenderer.draw(context, left.number.toString(), f.sign, HERO.last(), inner)
        rv.show(R.id.x_big, k, big) { it.text }
        rv.show(R.id.x_unit, k, unitPic) { it.text }
        restPic?.let { rv.show(R.id.x_rest, k, it) { p -> p.muted } }
        val heroH = maxOf(big.dp(context), unitPic.dp(context) + 6f + (restPic?.dp(context) ?: 0f))
        rv.setContentDescription(android.R.id.background,
            "${if (live) "Exam now" else "Next exam"}, $whenText: $name, ${next.code}, ${clockText(next.start)} to ${clockText(next.end)}, " +
                "room ${MayaImport.roomName(next.room)}. ${left.number} ${left.unit}${left.rest?.let { " $it" }.orEmpty()}.")
        val card = shown ?: return rv

        rv.setViewVisibility(R.id.x_card, View.VISIBLE)
        if (course != null) rv.setInt(R.id.x_card_bg, "setColorFilter", course.color) else rv.tint(R.id.x_card_bg, k) { it.accent }
        rv.show(R.id.x_name, k, card.title, ink)
        card.room?.let { rv.show(R.id.x_room, k, it, ink) }
        rv.show(R.id.x_meta, k, card.meta, ink)
        if (live) {
            val through = Duration.between(next.from, at).seconds / 60f / (next.end - next.start)
            rv.setViewVisibility(R.id.x_progress, View.VISIBLE)
            rv.setProgressBar(R.id.x_progress, 1000, (through * 1000).toInt(), false)
            rv.setColorStateList(R.id.x_progress, "setProgressTintList", ColorStateList.valueOf(ink(k.light)), ColorStateList.valueOf(ink(k.dark)))
            rv.setColorStateList(R.id.x_progress, "setProgressBackgroundTintList",
                ColorStateList.valueOf((ink(k.light) and 0xFFFFFF) or 0x2E000000), ColorStateList.valueOf((ink(k.dark) and 0xFFFFFF) or 0x2E000000))
        }

        // The exams after it, as many as fit under the card; the room left over goes below them.
        var room = tall - top - heroH - GAP - card.height - 6f
        val later = exams.filter { it.until > at && it != next }
        val rows = mutableListOf<RemoteViews>()
        for (e in later) {
            val c = timetable.courses.firstOrNull { it.code == e.code }
            val row = RemoteViews(context.packageName, R.layout.widget_exam_row)
            // A narrow list has room for the date only ("4 Feb").
            val day = if (inner < ROOM_BESIDE) "${e.date.dayOfMonth} ${e.date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}"
                else "${WidgetRenderer.shortDate(e.date)} ${clockText(e.start)}"
            val whenPic = row.picture(context, R.id.r_when, k, day, f.mono, 11f, inner * 0.5f) { it.muted }
            val nameRoomRow = inner - 16f - whenPic.wide(context) - 8f
            val namePicRow = row.picture(context, R.id.r_name, k, fitName(context, c, c?.name ?: e.code, 13f, nameRoomRow, f.body), f.body, 13f, nameRoomRow) { it.text }
            val rowH = (if (rows.isEmpty()) 0f else 1f) + 18f + maxOf(namePicRow.dp(context), whenPic.dp(context), 8f)
            if (rowH > room) break
            room -= rowH
            if (rows.isEmpty()) row.setViewVisibility(R.id.r_line, View.GONE) else row.tint(R.id.r_line, k) { it.line }
            if (c != null) row.setInt(R.id.r_dot, "setColorFilter", c.color) else row.tint(R.id.r_dot, k) { it.accent }
            row.setContentDescription(R.id.r_name, "Then ${c?.name ?: e.code}, ${WidgetRenderer.shortDate(e.date)} ${clockText(e.start)}")
            rows += row
        }
        if (rows.isNotEmpty()) {
            rv.setViewVisibility(R.id.x_list, View.VISIBLE)
            rv.setViewLayoutMargin(R.id.x_list, RemoteViews.MARGIN_TOP, 6f, COMPLEX_UNIT_DIP)
            rows.forEach { rv.addView(R.id.x_list, it) }
            // The card under the time left, and the space below the list.
            rv.setViewVisibility(R.id.x_gap, View.GONE)
            rv.setViewVisibility(R.id.x_end, View.VISIBLE)
        }
        return rv
    }

    /**
     * A course's [name] for one line of [room] dp: the user's own short name for it (Settings › Short names) first,
     * as Week does; else the full name, or the course's short name when the full one doesn't fit.
     */
    private fun fitName(c: Context, course: Course?, name: String, size: Float, room: Float, face: android.graphics.Typeface): String {
        course?.form?.let { return it }
        if (course == null || WidgetRenderer.measure(c, name, face, size) <= room) return name
        return course.short
    }
}
