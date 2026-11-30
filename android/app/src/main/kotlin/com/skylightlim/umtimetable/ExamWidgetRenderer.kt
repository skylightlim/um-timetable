package com.skylightlim.umtimetable

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.util.TypedValue.COMPLEX_UNIT_DIP
import android.view.Gravity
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
 * Builds the exam countdown widget for one size. Where a page has room for the exam's card, each exam ahead gets a
 * page in a stack, swiped through (up or down), each counting down to its own exam: what and when, the time left
 * large, the exam on a card in its course's colour (as Day's exam card), and the exams after it where there's room.
 * With one exam ahead, the page alone. Too small for the card (2×1), the time to the next exam alone. In the app's
 * typefaces and the theme's colours, as [WidgetRenderer] draws the timetable widget. Before any exams are known, or
 * once they're over, it says where to get them.
 */
object ExamWidgetRenderer {

    // The layout's own sizes (res/layout/widget_exam_page.xml), in dp.
    private const val PAD = 14f
    private const val GAP = 12f
    private const val CARD_PAD_H = 12f
    private const val CARD_PAD_V = 11f

    /**
     * How big a page is in the stack: StackView lays each one out at 90% of its own width and height, inside a 4 dp
     * frame; the other tenth is where the three pages behind peek out, a thirtieth each, above and to the right.
     */
    private const val STACK_SHARE = 0.9f
    private const val STACK_FRAME = 4f
    private const val PEEKS = 30f
    /**
     * A stacked page's padding: this, or more along the edges the pages behind it peek out at (their strip and 8 dp,
     * so not even the round corner in front shows a letter of theirs): only their edges show.
     */
    private const val STACK_PAD = 12f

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
        val pkg = context.packageName
        val rv = RemoteViews(pkg, R.layout.widget_exam)
        val k = WidgetRenderer.colors(context, look)
        val f = WidgetRenderer.faces(context)
        rv.backTint(android.R.id.background, k) { it.surface }
        // The exams are listed in Settings › Exams, which also gets them from MAYA.
        rv.setOnClickPendingIntent(android.R.id.background, Notify.openApp(context, "settings"))

        val ahead = exams.filter { it.until > at }
        if (ahead.isEmpty()) {
            empty(context, rv, k, f, exams.isEmpty(), widthDp - 2 * PAD, heightDp - 2 * PAD)
            return rv
        }
        if (ahead.size > 1) {
            // Each page as wide and tall as the stack gives it (1 dp spare for rounding): StackView only offers "at
            // most" that, and given a smaller page, spreads the pages behind further apart, to show their insides.
            val box = Box(
                widthDp * STACK_SHARE - 2 * STACK_FRAME - 1f, heightDp * STACK_SHARE - 2 * STACK_FRAME - 1f,
                start = STACK_PAD, top = maxOf(STACK_PAD, heightDp / PEEKS + 8f), end = maxOf(STACK_PAD, widthDp / PEEKS + 8f), bottom = STACK_PAD,
            )
            val first = RemoteViews(pkg, R.layout.widget_exam_page)
            if (page(context, first, k, f, timetable, ahead, 0, at, box, stacked = true)) {
                val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
                items.addItem(key(ahead[0]), first)
                for (i in 1 until ahead.size) {
                    items.addItem(key(ahead[i]), RemoteViews(pkg, R.layout.widget_exam_page).also { page(context, it, k, f, timetable, ahead, i, at, box, stacked = true) })
                }
                rv.setViewVisibility(R.id.x_page, View.GONE)
                rv.setViewVisibility(R.id.x_stack, View.VISIBLE)
                rv.setRemoteAdapter(R.id.x_stack, items.build())
                rv.setPendingIntentTemplate(R.id.x_stack, openTemplate(context))
                // The pages are cards on the ground, as the app's are.
                rv.backTint(android.R.id.background, k) { it.ground }
                return rv
            }
        }
        page(context, rv, k, f, timetable, ahead, 0, at, Box(widthDp, heightDp, PAD, PAD, PAD, PAD), stacked = false)
        return rv
    }

    /** A page's size and padding, in dp. */
    private class Box(val w: Float, val h: Float, val start: Float, val top: Float, val end: Float, val bottom: Float) {
        val inner get() = w - start - end
        val tall get() = h - top - bottom
    }

    /** A page's lasting id in the stack, so it stays the one shown when the minute's new pages come. */
    private fun key(e: Exam): Long = "${e.date} ${e.start} ${e.code}".hashCode().toLong()

    /** Settings, for a tap on a page in the stack (a page can't hold its own PendingIntent, only fill in this one's). */
    private fun openTemplate(c: Context): PendingIntent = PendingIntent.getActivity(
        c, "exam-stack".hashCode(),
        Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_VIEW, "settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** No exam ahead: none fetched yet, or [none] false, they're all over. The label and the note go first when short. */
    private fun empty(c: Context, rv: RemoteViews, k: WidgetRenderer.Colors, f: WidgetRenderer.Faces, none: Boolean, inner: Float, tall: Float) {
        val title = if (none) "No exams yet" else "All done"
        val note = if (none) "Settings › Exams gets them from MAYA" else "Settings › Exams gets the next ones from MAYA"
        val label = WidgetRenderer.draw(c, "EXAMS", f.bold, 11f, inner, spacing = 0.12f)
        val titleSize = floatArrayOf(30f, 26f, 22f).firstOrNull { WidgetRenderer.measure(c, title, f.sign, it) <= inner } ?: 22f
        val titlePic = WidgetRenderer.draw(c, title, f.sign, titleSize, inner)
        val notePic = WidgetRenderer.draw(c, note, f.body, 13f, inner, 3)
        val withLabel = label.dp(c) + GAP + titlePic.dp(c) <= tall
        if (withLabel) rv.show(R.id.x_label, k, label) { it.accentText } else hideHead(rv)
        rv.show(R.id.x_big, k, titlePic) { it.text }
        if ((if (withLabel) label.dp(c) + GAP else 0f) + titlePic.dp(c) + 8f + notePic.dp(c) <= tall) rv.show(R.id.x_note, k, notePic) { it.muted }
        rv.setContentDescription(android.R.id.background, "Exams: $title. $note.")
    }

    /** The label row gone, and the time left (or the title) centred on the page. */
    private fun hideHead(rv: RemoteViews) {
        rv.setViewVisibility(R.id.x_head, View.GONE)
        rv.setViewVisibility(R.id.x_top, View.VISIBLE)
        rv.setViewLayoutMargin(R.id.x_count, RemoteViews.MARGIN_TOP, 0f, COMPLEX_UNIT_DIP)
        rv.setInt(R.id.x_count, "setGravity", Gravity.CENTER_HORIZONTAL)
    }

    /** How a page with the exam's card is laid out, tried in order until one fits ([page]). */
    private enum class Card { FULL, COMPACT, TINY }
    private class Plan(val label: Boolean, val restBelow: Boolean, val card: Card, val minHero: Float)
    private val PLANS = listOf(
        // The label and when; the rest of the time beside the number; the card with its note, then without.
        Plan(true, false, Card.FULL, HERO_WITH_CARD),
        Plan(true, false, Card.COMPACT, HERO_WITH_CARD),
        // Narrow: the rest of the time under the number.
        Plan(true, true, Card.COMPACT, HERO_WITH_CARD),
        // Narrowest (a 2×2 stack): no label, a smaller number, the date and hall on the card.
        Plan(false, true, Card.TINY, 44f),
    )

    /**
     * Fills page [rv] (sized and padded as [box]) for exam [index] of [ahead]: true when it has the exam's card,
     * false when there was room only for the time left, shown alone (2×1). A [stacked] page is a card of its own in
     * the stack.
     */
    private fun page(
        context: Context, rv: RemoteViews, k: WidgetRenderer.Colors, f: WidgetRenderer.Faces, timetable: Timetable,
        ahead: List<Exam>, index: Int, at: LocalDateTime, box: Box, stacked: Boolean,
    ): Boolean {
        val inner = box.inner
        val tall = box.tall
        val next = ahead[index]
        val d = context.resources.displayMetrics.density
        rv.setViewPadding(R.id.x_page, (box.start * d).toInt(), (box.top * d).toInt(), (box.end * d).toInt(), (box.bottom * d).toInt())
        if (stacked) {
            rv.setViewLayoutWidth(R.id.x_page, box.w, COMPLEX_UNIT_DIP)
            rv.setViewLayoutHeight(R.id.x_page, box.h, COMPLEX_UNIT_DIP)
            rv.setInt(R.id.x_page, "setBackgroundResource", R.drawable.card_fill)
            rv.backTint(R.id.x_page, k) { it.surface }
            rv.setOnClickFillInIntent(R.id.x_page, Intent())
        }
        val live = next.from <= at
        val minutes = ceil(Duration.between(at, if (live) next.until else next.from).seconds / 60.0).toInt()
        val left = Countdown.of(minutes, live)
        val days = ChronoUnit.DAYS.between(at.toLocalDate(), next.date).toInt()
        val dayMonth = "${next.date.dayOfMonth} ${next.date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}"
        val whenText = when {
            live -> "until ${clockText(next.end)}"
            days == 0 -> "today"
            days == 1 -> "tomorrow"
            else -> WidgetRenderer.shortDate(next.date)
        }
        val labelText = when {
            live -> "EXAM NOW"
            index == 0 -> "NEXT EXAM"
            else -> "EXAM ${index + 1} OF ${ahead.size}"
        }
        val label = WidgetRenderer.draw(context, labelText, f.bold, 11f, inner, spacing = 0.12f)
        // When, in what room is left beside the label: shortened ("4 FEB", "11:00"), or null when it doesn't fit.
        val whenPic = when {
            live -> listOf(whenText, clockText(next.end))
            days >= 2 -> listOf(whenText, dayMonth)
            else -> listOf(whenText)
        }.asSequence().map { WidgetRenderer.draw(context, it.uppercase(), f.bold, 11f, inner, spacing = 0.12f) }
            .firstOrNull { it.wide(context) <= inner - label.wide(context) - 8f }

        // The card: drawn first, as the large number gets the height it leaves. A narrow card has the hall in its
        // small line rather than beside the name; a compact one keeps to a line each, without the note; a tiny one
        // has the date and the hall under the name, as its page has no label.
        val course = timetable.courses.firstOrNull { it.code == next.code }
        val name = course?.name ?: next.code
        val ink: (Palette) -> Int = if (course != null) { p -> p.ink } else { p -> p.accentInk }
        val cardInner = inner - 2 * CARD_PAD_H
        val narrow = cardInner < ROOM_BESIDE
        class Drawn(val title: Bitmap, val room: Bitmap?, val meta: Bitmap) {
            val height = 2 * CARD_PAD_V + maxOf(title.dp(context), room?.dp(context) ?: 0f) + 7f + meta.dp(context) + if (live) 13f else 0f
        }
        /** The card as [mode] draws it, or null when its small line would be cut short (the next plan does better). */
        fun card(mode: Card): Drawn? {
            val room = if (narrow || mode == Card.TINY) null else WidgetRenderer.draw(context, next.shortRoom, f.sign, 28f, cardInner * 0.45f)
            val nameRoom = cardInner - (room?.let { it.wide(context) + 8f } ?: 0f)
            val full = mode == Card.FULL
            val namePic = WidgetRenderer.draw(context, if (full) name else fitName(context, course, name, 15f, nameRoom, f.semi), f.semi, 15f, nameRoom, if (full) 2 else 1)
            if (mode == Card.TINY) {
                val time = if (live) "until ${clockText(next.end)}" else "$dayMonth ${clockText(next.start)}"
                return Drawn(namePic, null, WidgetRenderer.draw(context, "$time\n${next.shortRoom}", f.body, 12f, cardInner, 2))
            }
            // A narrow compact card's line has room for the hall and the start only.
            val times = if (narrow && !full) clockText(next.start) else "${clockText(next.start)}–${clockText(next.end)}"
            val meta = listOf(if (narrow) next.shortRoom else next.code, times, if (full) next.note else "")
                .filter { it.isNotEmpty() }.joinToString(" · ")
            if (!full && WidgetRenderer.measure(context, meta, f.mono, 11f) > cardInner) return null
            return Drawn(namePic, room, WidgetRenderer.draw(context, meta, f.mono, 11f, cardInner, if (full) 2 else 1))
        }

        // The large number, its unit and the rest: the largest size that fits with the plan's label and card.
        val unitText = left.unit.uppercase()
        val unitLine = WidgetRenderer.draw(context, unitText, f.bold, 13f, inner, spacing = 0.12f)
        val unitWords = unitText.split(" ").map { WidgetRenderer.draw(context, it, f.bold, 13f, inner, spacing = 0.12f).wide(context) }
        val restPic = left.rest?.let { WidgetRenderer.draw(context, it, f.body, 13f, inner) }
        /** The number, and its unit beside it: on one line, or on two ("HOUR / LEFT") where one is too wide. */
        class Hero(val number: Bitmap, val unit: Bitmap, val restBelow: Boolean) {
            val height = restPic?.let { 6f + it.dp(context) }.let { rest ->
                if (restBelow) maxOf(number.dp(context), unit.dp(context)) + (rest ?: 0f) else maxOf(number.dp(context), unit.dp(context) + (rest ?: 0f))
            }
        }
        fun hero(size: Float, room: Float, restBelow: Boolean): Hero? {
            val pic = WidgetRenderer.draw(context, left.number.toString(), f.sign, size, inner)
            val beside = inner - pic.wide(context) - 8f
            if (!restBelow && (restPic?.wide(context) ?: 0f) > beside) return null
            val unit = when {
                unitLine.wide(context) <= beside -> unitLine
                unitWords.all { it <= beside } -> WidgetRenderer.draw(context, unitText, f.bold, 13f, beside, 2, 0.12f)
                else -> return null
            }
            return Hero(pic, unit, restBelow).takeIf { it.height <= room }
        }
        fun showHero(h: Hero) {
            rv.show(R.id.x_big, k, h.number) { it.text }
            rv.show(R.id.x_unit, k, h.unit) { it.text }
            restPic?.let { rv.show(if (h.restBelow) R.id.x_rest_below else R.id.x_rest, k, it) { p -> p.muted } }
        }
        val words = "${left.number} ${left.unit}${left.rest?.let { " $it" }.orEmpty()}"

        var plan: Plan? = null
        var drawn: Drawn? = null
        var big: Hero? = null
        for (p in PLANS) {
            // A label without its date leaves the date nowhere: only the tiny card, which has it, goes without.
            if (p.label && whenPic == null) continue
            val c = card(p.card) ?: continue
            val top = if (p.label) label.dp(context) + GAP else 0f
            big = HERO.asSequence().filter { it >= p.minHero }.mapNotNull { hero(it, tall - top - GAP - c.height, p.restBelow) }.firstOrNull()
            if (big != null) { plan = p; drawn = c; break }
        }
        if (plan == null || drawn == null || big == null) {
            // Only the time left (2×1), centred: no label, no exam.
            hideHead(rv)
            showHero(HERO.asSequence().mapNotNull { hero(it, tall, false) }.firstOrNull()
                ?: HERO.asSequence().mapNotNull { hero(it, tall, true) }.firstOrNull()
                ?: Hero(WidgetRenderer.draw(context, left.number.toString(), f.sign, HERO.last(), inner), unitLine, true))
            rv.setContentDescription(R.id.x_page, "${if (live) "Exam now" else "Next exam"}: $words")
            return false
        }

        if (plan.label) {
            rv.show(R.id.x_label, k, label) { it.accentText }
            whenPic?.let { rv.show(R.id.x_when, k, it) { p -> p.muted } }
        } else {
            rv.setViewVisibility(R.id.x_head, View.GONE)
            rv.setViewLayoutMargin(R.id.x_count, RemoteViews.MARGIN_TOP, 0f, COMPLEX_UNIT_DIP)
        }
        showHero(big)
        val heroH = big.height
        rv.setContentDescription(R.id.x_page,
            "${labelText.lowercase().replaceFirstChar { it.uppercase() }}, $whenText: $name, ${next.code}, ${clockText(next.start)} to ${clockText(next.end)}, " +
                "room ${MayaImport.roomName(next.room)}. $words." + if (stacked) " Swipe for the others." else "")

        rv.setViewVisibility(R.id.x_card, View.VISIBLE)
        if (course != null) rv.setInt(R.id.x_card_bg, "setColorFilter", course.color) else rv.tint(R.id.x_card_bg, k) { it.accent }
        rv.show(R.id.x_name, k, drawn.title, ink)
        drawn.room?.let { rv.show(R.id.x_room, k, it, ink) }
        rv.show(R.id.x_meta, k, drawn.meta, ink)
        if (live) {
            val through = Duration.between(next.from, at).seconds / 60f / (next.end - next.start)
            rv.setViewVisibility(R.id.x_progress, View.VISIBLE)
            rv.setProgressBar(R.id.x_progress, 1000, (through * 1000).toInt(), false)
            rv.setColorStateList(R.id.x_progress, "setProgressTintList", ColorStateList.valueOf(ink(k.light)), ColorStateList.valueOf(ink(k.dark)))
            rv.setColorStateList(R.id.x_progress, "setProgressBackgroundTintList",
                ColorStateList.valueOf((ink(k.light) and 0xFFFFFF) or 0x2E000000), ColorStateList.valueOf((ink(k.dark) and 0xFFFFFF) or 0x2E000000))
        }

        // The exams after it, as many as fit under the card; the room left over goes below them.
        var room = tall - (if (plan.label) label.dp(context) + GAP else 0f) - heroH - GAP - drawn.height - 6f
        val rows = mutableListOf<RemoteViews>()
        for (e in ahead.drop(index + 1)) {
            val c = timetable.courses.firstOrNull { it.code == e.code }
            val row = RemoteViews(context.packageName, R.layout.widget_exam_row)
            // A narrow list has room for the date only ("4 Feb").
            val day = if (inner < ROOM_BESIDE) "${e.date.dayOfMonth} ${e.date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}"
                else "${WidgetRenderer.shortDate(e.date)} ${clockText(e.start)}"
            val whenRow = WidgetRenderer.draw(context, day, f.mono, 11f, inner * 0.5f)
            val nameRoomRow = inner - 16f - whenRow.wide(context) - 8f
            // Too narrow for a name (a 2×4 stack): no list; the exams after it are a swipe away.
            if (nameRoomRow < 60f) break
            val nameRow = WidgetRenderer.draw(context, fitName(context, c, c?.name ?: e.code, 13f, nameRoomRow, f.body), f.body, 13f, nameRoomRow)
            val rowH = (if (rows.isEmpty()) 0f else 1f) + 18f + maxOf(nameRow.dp(context), whenRow.dp(context), 8f)
            if (rowH > room) break
            room -= rowH
            row.show(R.id.r_when, k, whenRow) { it.muted }
            row.show(R.id.r_name, k, nameRow) { it.text }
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
        return true
    }

    /**
     * A course's [name] for one line of [room] dp: the user's own short name for it (Settings › Short names) first,
     * as Week does; else the full name or the course's short name, whichever fits; else the name cut short, or where
     * that would leave only a few letters ("Computi…" could be two courses), the code.
     */
    private fun fitName(c: Context, course: Course?, name: String, size: Float, room: Float, face: android.graphics.Typeface): String {
        course?.form?.let { return it }
        if (course == null) return name
        return listOf(name, course.short).firstOrNull { WidgetRenderer.measure(c, it, face, size) <= room }
            ?: if (room >= 110f) name else course.code
    }
}
