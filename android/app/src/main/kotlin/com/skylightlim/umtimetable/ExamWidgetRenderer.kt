package com.skylightlim.umtimetable

import android.appwidget.AppWidgetManager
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The unit the exam countdown counts in: [DAYS] says days, hours and minutes as they come ("40 days 6 h 30 min");
 * the others convert the whole time ("1.3 months", "0.11 years", "57,990 minutes", "3,479,400 seconds"). A tap on
 * the time moves to the [next] one.
 */
enum class CountUnit {
    DAYS, MONTHS, YEARS, MINUTES, SECONDS;

    fun next(): CountUnit = entries[(ordinal + 1) % entries.size]
}

/**
 * Time left as the exam countdown shows it: [number] large, then its [unit] and the [rest] beside it.
 * 12 · "days" · "4 h 20 min"; 3 · "hours" · "20 min"; 35 · "min". [left] counts down to an exam's end ("hours left").
 */
data class Countdown(val number: String, val unit: String, val rest: String?) {
    companion object {
        private const val MONTH = 30.4375 * 86_400 // a year's twelfth, in seconds
        private const val YEAR = 365.25 * 86_400

        /**
         * [seconds] left in [unit]; months and years only once they say more than "0.0" (from about three days),
         * else the next unit that does.
         */
        fun of(seconds: Long, left: Boolean = false, unit: CountUnit = CountUnit.DAYS): Countdown {
            val s = seconds.coerceAtLeast(0)
            val tail = if (left) " left" else ""
            return when (unit) {
                CountUnit.MONTHS -> if (s < MONTH / 10) of(s, left, unit.next()) else Countdown("%.1f".format(Locale.ENGLISH, s / MONTH), "months$tail", null)
                CountUnit.YEARS -> if (s < YEAR / 100) of(s, left, unit.next()) else Countdown("%.2f".format(Locale.ENGLISH, s / YEAR), "years$tail", null)
                CountUnit.MINUTES -> ((s + 59) / 60).let { Countdown("%,d".format(Locale.ENGLISH, it), (if (it == 1L) "minute" else "minutes") + tail, null) }
                CountUnit.SECONDS -> Countdown("%,d".format(Locale.ENGLISH, s), (if (s == 1L) "second" else "seconds") + tail, null)
                CountUnit.DAYS -> {
                    val m = ((s + 59) / 60).toInt()
                    when {
                        m >= 1440 -> Countdown("${m / 1440}", (if (m / 1440 == 1) "day" else "days") + tail, (m % 1440).takeIf { it > 0 }?.let { durationText(it) })
                        m >= 60 -> Countdown("${m / 60}", (if (m / 60 == 1) "hour" else "hours") + tail, (m % 60).takeIf { it > 0 }?.let { "$it min" })
                        else -> Countdown("$m", "min$tail", null)
                    }
                }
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
    private val HERO = floatArrayOf(144f, 128f, 112f, 100f, 88f, 76f, 68f, 60f, 52f, 46f, 40f, 36f, 32f, 28f, 26f)
    /** Below this the number gives the card up rather than shrinking further. */
    private const val HERO_WITH_CARD = 52f
    /** A card narrower than this has no room for the hall beside the name: it goes in the small line. */
    private const val ROOM_BESIDE = 240f

    /**
     * The widget [widgetId] at [widthDp] × [heightDp] at [at], with the user's [exams] (in order), counting in [unit];
     * [look] instead of the one chosen in Settings.
     */
    fun build(
        context: Context, timetable: Timetable, exams: List<Exam>, at: LocalDateTime, widthDp: Float, heightDp: Float,
        look: Look = Look.load(context), unit: CountUnit = CountUnit.DAYS, widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
    ): RemoteViews {
        val pkg = context.packageName
        val rv = RemoteViews(pkg, R.layout.widget_exam)
        val k = WidgetRenderer.colors(context, look)
        val f = WidgetRenderer.faces(context)
        // Every view's state is set on every update: the home screen applies an update over the views it shows (the
        // last minute's, or another size's before a resize), so anything left unsaid stays as it was.
        rv.backTint(android.R.id.background, k) { it.surface }
        rv.setViewVisibility(R.id.x_page, View.VISIBLE)
        rv.setViewVisibility(R.id.x_stack, View.GONE)
        rv.setInt(R.id.x_page, "setBackgroundResource", 0)
        // The exams are listed in Settings › Exams, which also gets them from MAYA.
        val alone = Taps(context, widgetId, stacked = false)
        alone.settings(rv, android.R.id.background)

        val ahead = exams.filter { it.until > at }
        if (ahead.isEmpty()) {
            empty(context, rv, k, f, exams.isEmpty(), widthDp - 2 * PAD, heightDp - 2 * PAD, alone)
            return rv
        }
        if (ahead.size > 1) {
            // Each page as wide and tall as the stack gives it (1 dp spare for rounding): StackView only offers "at
            // most" that, and given a smaller page, spreads the pages behind further apart, to show their insides.
            val box = Box(
                widthDp * STACK_SHARE - 2 * STACK_FRAME - 1f, heightDp * STACK_SHARE - 2 * STACK_FRAME - 1f,
                start = STACK_PAD, top = maxOf(STACK_PAD, heightDp / PEEKS + 8f), end = maxOf(STACK_PAD, widthDp / PEEKS + 8f), bottom = STACK_PAD,
            )
            val taps = Taps(context, widgetId, stacked = true)
            val first = RemoteViews(pkg, R.layout.widget_exam_page)
            if (page(context, first, k, f, timetable, ahead, 0, at, box, unit, taps)) {
                val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
                items.addItem(key(ahead[0]), first)
                for (i in 1 until ahead.size) {
                    items.addItem(key(ahead[i]), RemoteViews(pkg, R.layout.widget_exam_page).also { page(context, it, k, f, timetable, ahead, i, at, box, unit, taps) })
                }
                rv.setViewVisibility(R.id.x_page, View.GONE)
                rv.setViewVisibility(R.id.x_stack, View.VISIBLE)
                rv.setRemoteAdapter(R.id.x_stack, items.build())
                rv.setPendingIntentTemplate(R.id.x_stack, ExamWidget.template(context, widgetId))
                // The pages are cards on the ground, as the app's are.
                rv.backTint(android.R.id.background, k) { it.ground }
                return rv
            }
        }
        page(context, rv, k, f, timetable, ahead, 0, at, Box(widthDp, heightDp, PAD, PAD, PAD, PAD), unit, alone)
        return rv
    }

    /** A page's size and padding, in dp. */
    private class Box(val w: Float, val h: Float, val start: Float, val top: Float, val end: Float, val bottom: Float) {
        val inner get() = w - start - end
        val tall get() = h - top - bottom
    }

    /**
     * What a tap on a part of a page does: on the time, the next unit ([ExamWidget]); on an exam, Week at its week; else
     * Settings. A page in the stack can't hold PendingIntents of its own, only fill in the stack's one ([ExamWidget.template]).
     */
    private class Taps(val c: Context, val widgetId: Int, val stacked: Boolean) {
        fun cycle(rv: RemoteViews, id: Int) =
            if (stacked) rv.setOnClickFillInIntent(id, Intent().putExtra(ExamWidget.EXTRA_DO, ExamWidget.DO_CYCLE))
            else rv.setOnClickPendingIntent(id, ExamWidget.cycle(c, widgetId))

        fun week(rv: RemoteViews, id: Int, date: LocalDate) =
            if (stacked) rv.setOnClickFillInIntent(id, Intent().putExtra(ExamWidget.EXTRA_DO, ExamWidget.DO_WEEK).putExtra(ExamWidget.EXTRA_DATE, date.toString()))
            else rv.setOnClickPendingIntent(id, ExamWidget.openWeek(c, date))

        fun settings(rv: RemoteViews, id: Int) =
            if (stacked) rv.setOnClickFillInIntent(id, Intent().putExtra(ExamWidget.EXTRA_DO, ExamWidget.DO_SETTINGS))
            else rv.setOnClickPendingIntent(id, Notify.openApp(c, "settings"))
    }

    /** A page's lasting id in the stack, so it stays the one shown when the minute's new pages come. */
    private fun key(e: Exam): Long = "${e.date} ${e.start} ${e.code}".hashCode().toLong()

    /** Every part of a page as the layout has it, before a page says what it shows (see [build]). */
    private fun reset(rv: RemoteViews) {
        for (id in intArrayOf(R.id.x_top, R.id.x_when, R.id.x_when_below, R.id.x_rest, R.id.x_rest_below, R.id.x_note, R.id.x_card, R.id.x_room, R.id.x_progress, R.id.x_list, R.id.x_end)) {
            rv.setViewVisibility(id, View.GONE)
        }
        for (id in intArrayOf(R.id.x_head, R.id.x_label, R.id.x_gap, R.id.x_unit)) rv.setViewVisibility(id, View.VISIBLE)
        rv.removeAllViews(R.id.x_list)
        rv.setViewLayoutMargin(R.id.x_count, RemoteViews.MARGIN_TOP, GAP, COMPLEX_UNIT_DIP)
        rv.setViewLayoutMargin(R.id.x_list, RemoteViews.MARGIN_TOP, 0f, COMPLEX_UNIT_DIP)
        rv.setInt(R.id.x_count, "setGravity", Gravity.START or Gravity.TOP)
    }

    /** No exam ahead: none fetched yet, or [none] false, they're all over. The label and the note go first when short. */
    private fun empty(c: Context, rv: RemoteViews, k: WidgetRenderer.Colors, f: WidgetRenderer.Faces, none: Boolean, inner: Float, tall: Float, taps: Taps) {
        reset(rv)
        val d = c.resources.displayMetrics.density
        rv.setViewPadding(R.id.x_page, (PAD * d).toInt(), (PAD * d).toInt(), (PAD * d).toInt(), (PAD * d).toInt())
        taps.settings(rv, R.id.x_page)
        val title = if (none) "No exams yet" else "All done"
        val note = if (none) "Settings › Exams gets them from MAYA" else "Settings › Exams gets the next ones from MAYA"
        val label = WidgetRenderer.draw(c, "EXAMS", f.bold, 11f, inner, spacing = 0.12f)
        val titleSize = floatArrayOf(30f, 26f, 22f).firstOrNull { WidgetRenderer.measure(c, title, f.sign, it) <= inner } ?: 22f
        val titlePic = WidgetRenderer.draw(c, title, f.sign, titleSize, inner)
        val notePic = WidgetRenderer.draw(c, note, f.body, 13f, inner, 3)
        val withLabel = label.dp(c) + GAP + titlePic.dp(c) <= tall
        if (withLabel) rv.show(R.id.x_label, k, label) { it.accentText } else hideHead(rv)
        rv.show(R.id.x_big, k, titlePic) { it.text }
        rv.setViewVisibility(R.id.x_unit, View.GONE)
        if ((if (withLabel) label.dp(c) + GAP else 0f) + titlePic.dp(c) + 8f + notePic.dp(c) <= tall) rv.show(R.id.x_note, k, notePic) { it.muted }
        rv.setContentDescription(R.id.x_page, "Exams: $title. $note.")
    }

    /** The label row gone, and the time left (or the title) centred on the page. */
    private fun hideHead(rv: RemoteViews) {
        rv.setViewVisibility(R.id.x_head, View.GONE)
        rv.setViewVisibility(R.id.x_top, View.VISIBLE)
        rv.setViewLayoutMargin(R.id.x_count, RemoteViews.MARGIN_TOP, 0f, COMPLEX_UNIT_DIP)
        rv.setInt(R.id.x_count, "setGravity", Gravity.CENTER_HORIZONTAL or Gravity.TOP)
    }

    /** How a page with the exam's card is laid out, tried in order until one fits ([page]). */
    private enum class Card { FULL, COMPACT, SMALL }
    private class Plan(val below: Boolean, val card: Card, val minHero: Float)
    private val PLANS = listOf(
        // The rest of the time beside the number; the card with its note, then without.
        Plan(false, Card.FULL, HERO_WITH_CARD),
        Plan(false, Card.COMPACT, HERO_WITH_CARD),
        // Narrow: the rest of the time (or a long number's unit) under the number.
        Plan(true, Card.COMPACT, HERO_WITH_CARD),
        // Narrowest (a 2×2 stack): a small card, the time and the hall under the name, and a smaller number.
        Plan(true, Card.SMALL, 36f),
    )

    /** Where the unit and the rest of the time go: beside the number; the unit beside, the rest under; the unit under. */
    private enum class Place { BESIDE, REST_BELOW, UNIT_BELOW }

    /**
     * Fills page [rv] (sized and padded as [box]) for exam [index] of [ahead], counting in [unit]: true when it has
     * the exam's card, false when there was room only for the time left, shown alone (2×1). [taps] says what a tap
     * on each part does (a page in the stack is a card of its own there). A page with the card always says which exam
     * and when ("NEXT EXAM", "THU 4 FEB", the date under the label where there's no room beside it).
     */
    private fun page(
        context: Context, rv: RemoteViews, k: WidgetRenderer.Colors, f: WidgetRenderer.Faces, timetable: Timetable,
        ahead: List<Exam>, index: Int, at: LocalDateTime, box: Box, unit: CountUnit, taps: Taps,
    ): Boolean {
        val inner = box.inner
        val tall = box.tall
        val next = ahead[index]
        val d = context.resources.displayMetrics.density
        reset(rv)
        rv.setViewPadding(R.id.x_page, (box.start * d).toInt(), (box.top * d).toInt(), (box.end * d).toInt(), (box.bottom * d).toInt())
        if (taps.stacked) {
            rv.setViewLayoutWidth(R.id.x_page, box.w, COMPLEX_UNIT_DIP)
            rv.setViewLayoutHeight(R.id.x_page, box.h, COMPLEX_UNIT_DIP)
            rv.setInt(R.id.x_page, "setBackgroundResource", R.drawable.card_fill)
            rv.backTint(R.id.x_page, k) { it.surface }
        }
        // A narrow page (a 2×2) has tighter gaps and a tighter card.
        val tight = inner < 140f
        val gap = if (tight) 8f else GAP
        val padH = if (tight) 10f else CARD_PAD_H
        val padV = if (tight) 9f else CARD_PAD_V
        rv.setViewLayoutMargin(R.id.x_count, RemoteViews.MARGIN_TOP, gap, COMPLEX_UNIT_DIP)
        rv.setViewLayoutMargin(R.id.x_card, RemoteViews.MARGIN_TOP, gap, COMPLEX_UNIT_DIP)
        rv.setViewPadding(R.id.x_card_in, (padH * d).toInt(), (padV * d).toInt(), (padH * d).toInt(), (padV * d).toInt())
        // A tap on the time counts in the next unit; on the exam, Week at its week; anywhere else, Settings.
        taps.settings(rv, R.id.x_page)
        taps.cycle(rv, R.id.x_count)
        taps.cycle(rv, R.id.x_rest_below)
        taps.week(rv, R.id.x_card, next.date)
        val live = next.from <= at
        val left = Countdown.of(Duration.between(at, if (live) next.until else next.from).seconds, live, unit)
        val days = ChronoUnit.DAYS.between(at.toLocalDate(), next.date).toInt()
        val dayMonth = "${next.date.dayOfMonth} ${next.date.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)}"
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
        // When: beside the label, shortened if need be ("4 FEB", "11:00"); else whole, under it.
        val whens = when {
            live -> listOf(whenText, clockText(next.end))
            days >= 2 -> listOf(whenText, dayMonth)
            else -> listOf(whenText)
        }.map { WidgetRenderer.draw(context, it.uppercase(), f.bold, 11f, inner, spacing = 0.12f) }
        val whenBeside = whens.firstOrNull { it.wide(context) <= inner - label.wide(context) - 8f }
        val whenBelow = if (whenBeside != null) null else whens.firstOrNull { it.wide(context) <= inner }
        val headH = label.dp(context) + (whenBelow?.let { 4f + it.dp(context) } ?: 0f)

        // The card: drawn first, as the large number gets the height it leaves. A narrow card has the hall in its
        // small line rather than beside the name; a compact one keeps to a line each, without the note; a small one
        // has the time and the hall under the name, on a line or two.
        val course = timetable.courses.firstOrNull { it.code == next.code }
        val name = course?.name ?: next.code
        val ink: (Palette) -> Int = if (course != null) { p -> p.ink } else { p -> p.accentInk }
        val cardInner = inner - 2 * padH
        val narrow = cardInner < ROOM_BESIDE
        class Drawn(val title: Bitmap, val room: Bitmap?, val meta: Bitmap) {
            val height = 2 * padV + maxOf(title.dp(context), room?.dp(context) ?: 0f) + 7f + meta.dp(context) + if (live) 13f else 0f
        }
        /** The card as [mode] draws it, or null when its small line would be cut short (the next plan does better). */
        fun card(mode: Card): Drawn? {
            val room = if (narrow || mode == Card.SMALL) null else WidgetRenderer.draw(context, next.shortRoom, f.sign, 28f, cardInner * 0.45f)
            val nameRoom = cardInner - (room?.let { it.wide(context) + 8f } ?: 0f)
            val full = mode == Card.FULL
            val namePic = WidgetRenderer.draw(context, if (full) name else fitName(context, course, name, 15f, nameRoom, f.semi), f.semi, 15f, nameRoom, if (full) 2 else 1)
            val range = "${clockText(next.start)}–${clockText(next.end)}"
            if (mode == Card.SMALL) {
                // The time and the hall on a line (the start alone if need be, a size smaller if need be), else on two.
                val line = sequenceOf(12f, 11f).flatMap { size -> sequenceOf(range, clockText(next.start)).map { "$it · ${next.shortRoom}" to size } }
                    .firstOrNull { (text, size) -> WidgetRenderer.measure(context, text, f.body, size) <= cardInner }
                val meta = line?.let { (text, size) -> WidgetRenderer.draw(context, text, f.body, size, cardInner) }
                    ?: WidgetRenderer.draw(context, "${clockText(next.start)}\n${next.shortRoom}", f.body, 11f, cardInner, 2)
                return Drawn(namePic, null, meta)
            }
            // A narrow compact card's line has room for the hall and the start only.
            val times = if (narrow && !full) clockText(next.start) else range
            val meta = listOf(if (narrow) next.shortRoom else next.code, times, if (full) next.note else "")
                .filter { it.isNotEmpty() }.joinToString(" · ")
            if (!full && WidgetRenderer.measure(context, meta, f.mono, 11f) > cardInner) return null
            return Drawn(namePic, room, WidgetRenderer.draw(context, meta, f.mono, 11f, cardInner, if (full) 2 else 1))
        }

        // The large number, its unit and the rest: the largest size that fits with the label and the plan's card.
        val restGap = if (tight) 4f else 6f
        rv.setViewLayoutMargin(R.id.x_rest_below, RemoteViews.MARGIN_TOP, restGap, COMPLEX_UNIT_DIP)
        /** The number, its unit (on one line, or on two: "HOUR / LEFT") and where they go. */
        class Hero(val numberPic: Bitmap, val unitPic: Bitmap, val restPic: Bitmap?, val place: Place) {
            val height = when (place) {
                Place.BESIDE -> maxOf(numberPic.dp(context), unitPic.dp(context) + (restPic?.let { 6f + it.dp(context) } ?: 0f))
                Place.REST_BELOW -> maxOf(numberPic.dp(context), unitPic.dp(context)) + (restPic?.let { restGap + it.dp(context) } ?: 0f)
                Place.UNIT_BELOW -> numberPic.dp(context) + restGap + unitPic.dp(context)
            }
        }
        /** [cd] drawn: its number at a size that fits, with its unit and rest. */
        class Count(val cd: Countdown) {
            val unitText = cd.unit.uppercase()
            val unitLine = WidgetRenderer.draw(context, unitText, f.bold, 13f, inner, spacing = 0.12f)
            val unitWords = unitText.split(" ").map { WidgetRenderer.draw(context, it, f.bold, 13f, inner, spacing = 0.12f).wide(context) }
            val restPic = cd.rest?.let { WidgetRenderer.draw(context, it, f.body, 13f, inner) }

            /** The number at [size] in [room] dp of height; [below], the rest of the time (or a long number's unit) may go under it. */
            fun hero(size: Float, room: Float, below: Boolean): Hero? {
                // Measured whole: a picture is cut short ("4,8…") at the room it's given.
                if (WidgetRenderer.measure(context, cd.number, f.sign, size) > inner) return null
                val pic = WidgetRenderer.draw(context, cd.number, f.sign, size, inner)
                val beside = inner - pic.wide(context) - 8f
                val unitBeside = when {
                    unitLine.wide(context) <= beside -> unitLine
                    unitWords.all { it <= beside } -> WidgetRenderer.draw(context, unitText, f.bold, 13f, beside, 2, 0.12f)
                    else -> null
                }
                val h = when {
                    unitBeside != null && (restPic?.wide(context) ?: 0f) <= beside -> Hero(pic, unitBeside, restPic, Place.BESIDE)
                    below && unitBeside != null -> Hero(pic, unitBeside, restPic, Place.REST_BELOW)
                    below && restPic == null && unitLine.wide(context) <= inner -> Hero(pic, unitLine, null, Place.UNIT_BELOW)
                    else -> null
                }
                return h?.takeIf { it.height <= room }
            }

            /** The largest number that fits in [room] dp of height, down to [least]. */
            fun largest(room: Float, below: Boolean, least: Float = HERO.last()) =
                HERO.asSequence().filter { it >= least }.mapNotNull { hero(it, room, below) }.firstOrNull()
        }
        fun showHero(h: Hero) {
            rv.show(R.id.x_big, k, h.numberPic) { it.text }
            if (h.place == Place.UNIT_BELOW) {
                rv.setViewVisibility(R.id.x_unit, View.GONE)
                rv.show(R.id.x_rest_below, k, h.unitPic) { it.text }
            } else {
                rv.show(R.id.x_unit, k, h.unitPic) { it.text }
                h.restPic?.let { rv.show(if (h.place == Place.REST_BELOW) R.id.x_rest_below else R.id.x_rest, k, it) { p -> p.muted } }
            }
        }
        val words = "${left.number} ${left.unit}${left.rest?.let { " $it" }.orEmpty()}"
        val shown = Count(left)
        // The page is laid out for the time in days, whatever the unit, so a tap on the time changes only the time:
        // the label, the card and whether there's a stack stay as they are.
        val reference = if (unit == CountUnit.DAYS) shown else Count(Countdown.of(Duration.between(at, if (live) next.until else next.from).seconds, live))

        var plan: Plan? = null
        var drawn: Drawn? = null
        var heroRoom = 0f
        if (whenBeside != null || whenBelow != null) for (p in PLANS) {
            val c = card(p.card) ?: continue
            heroRoom = tall - headH - gap - gap - c.height
            if (reference.largest(heroRoom, p.below, p.minHero) != null) { plan = p; drawn = c; break }
        }
        val big = if (plan == null) null else shown.largest(heroRoom, plan.below || shown !== reference)
            ?: shown.hero(HERO.last(), Float.MAX_VALUE, true)
        if (plan == null || drawn == null || big == null) {
            // Only the time left (2×1), centred: no label, no exam; a tap anywhere on it counts in the next unit.
            hideHead(rv)
            taps.cycle(rv, R.id.x_page)
            showHero(shown.largest(tall, false) ?: shown.largest(tall, true)
                ?: Hero(WidgetRenderer.draw(context, left.number, f.sign, HERO.last(), inner), shown.unitLine, null, Place.UNIT_BELOW))
            rv.setContentDescription(R.id.x_page, "${if (live) "Exam now" else "Next exam"}: $words. Tap for other units.")
            return false
        }

        rv.show(R.id.x_label, k, label) { it.accentText }
        whenBeside?.let { rv.show(R.id.x_when, k, it) { p -> p.muted } }
        whenBelow?.let { rv.show(R.id.x_when_below, k, it) { p -> p.muted } }
        showHero(big)
        val heroH = big.height
        rv.setContentDescription(R.id.x_count, "$words. Tap for other units.")
        rv.setContentDescription(R.id.x_card,
            "${labelText.lowercase().replaceFirstChar { it.uppercase() }}, $whenText: $name, ${next.code}, ${clockText(next.start)} to ${clockText(next.end)}, " +
                "room ${MayaImport.roomName(next.room)}. Tap for its week." + if (taps.stacked) " Swipe for the others." else "")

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

        // The exams after it, as many as fit under the card; the room left over goes below them. A tap on one: its week.
        var room = tall - headH - gap - heroH - gap - drawn.height - 6f
        val rows = mutableListOf<RemoteViews>()
        for (e in ahead.drop(index + 1)) {
            val c = timetable.courses.firstOrNull { it.code == e.code }
            val row = RemoteViews(context.packageName, R.layout.widget_exam_row)
            // A narrow list has room for the date only ("4 Feb").
            val day = if (inner < ROOM_BESIDE) "${e.date.dayOfMonth} ${e.date.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)}"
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
            taps.week(row, R.id.r_row, e.date)
            row.setContentDescription(R.id.r_row, "Then ${c?.name ?: e.code}, ${WidgetRenderer.shortDate(e.date)} ${clockText(e.start)}. Tap for its week.")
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
