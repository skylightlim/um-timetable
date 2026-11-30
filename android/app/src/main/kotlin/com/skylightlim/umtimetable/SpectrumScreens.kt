package com.skylightlim.umtimetable

import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.skylightlim.umtimetable.Motion.spring
import org.json.JSONObject
import java.util.Calendar

/** What the Spectrum screens need on top of [Host]. */
interface SpectrumHost : Host {
    val syncing: Boolean
    var openCourse: Int?
    /** A section of the open course shown as a page of its own (Spectrum shows it as a link or a card), or null. */
    val openSection: Int?
    /** Opens section [id]'s page over the page shown now; Back comes back to where it was. */
    fun showSection(id: Int)
    val expanded: MutableSet<String>
    /** The Courses list's folds, kept from one redraw to the next while they'd show the same ([SpectrumScreens.Fold]). */
    val folds: MutableMap<Int, SpectrumScreens.Fold>
    val seenNews: Set<String>
    val seenGrades: Set<String>
    /** A course's announcements ([news] ids) and marks ([grades], [SpectrumSync.gradeKey]) have been seen: their New goes, soon. */
    fun markSeen(news: Collection<String>, grades: Collection<String>) = Unit
    /** The course page as [SpectrumSync.courseContents] gives it, for [CourseOutline]. */
    fun courseContents(id: Int): JSONObject?
    fun courseError(id: Int): String?
    fun signIn()
    /** Sign out's question, its card flying out of [from] (the Sign out button) when there is one. */
    fun signOut(from: View? = null)
    fun refresh()
    /** The Sections tab on the left edge of a course page: shown with what a tap on it does, or put away (null). */
    fun sectionsTab(open: (() -> Unit)?) = Unit
    /** Scrolls the page so [v] (on it) is at the top, gliding there. */
    fun scrollTo(v: View) = Unit
    /** The page drawn again as it is now, where it's scrolled to, with no entrance (as each minute's redraw). */
    fun redraw() = render()
    /** MAYA, for the weekly timetable, or for the user's [exams] ([MayaActivity.EXTRA_EXAMS]). */
    fun openMaya(exams: Boolean = false)
    fun openTimeEdit()
    /** [then], once the app may read and write the phone's calendar (asked for if need be). */
    fun withCalendar(then: () -> Unit) = Unit
    fun enableNotifications()
    fun openAppSettings()
    /** The app's own "Mobile data & Wi‑Fi" page in Android's settings, where Background data is turned on. */
    fun openDataSettings()
    /** Settings' Check for updates: asks GitHub, and says how it went. */
    fun checkForUpdates()
    /** Settings' App tour: the new user's tour of the app again ([Tour]). */
    fun showTour() = Unit
    /** Light or dark, and the accent scheme, and choosing them (Settings). */
    val look: Look
    fun setLook(look: Look)
    val scheme: Scheme
    fun setScheme(scheme: Scheme)
}

object SpectrumScreens {
    private fun hm(ms: Long) = SpectrumStore.hm(ms)

    private fun dayLabel(ms: Long): String {
        val d = Calendar.getInstance().apply { timeInMillis = ms }
        val days = ((startOfDay(ms) - startOfDay(System.currentTimeMillis())) / 86_400_000.0).let { Math.round(it) }
        return when (days) {
            0L -> "Today"
            1L -> "Tomorrow"
            -1L -> "Yesterday"
            else -> "${DAY_SHORT[d.get(Calendar.DAY_OF_WEEK) - 1]} ${d.get(Calendar.DAY_OF_MONTH)} ${MONTHS[d.get(Calendar.MONTH)]}"
        }
    }

    /** Spectrum display names often end in " ." (an empty field after the name). */
    private val TRAILING_DOT = Regex("""\s+\.$""")

    private fun rel(ms: Long): String {
        val m = Math.round((ms - System.currentTimeMillis()) / 60_000.0)
        return if (m >= 0) "in ${span(ms)}" else "${span(ms)} ago"
    }

    /** How far [ms] is from now, either way: "40 min", "12 h", "3 d". */
    private fun span(ms: Long): String {
        val a = Math.abs(Math.round((ms - System.currentTimeMillis()) / 60_000.0))
        return when {
            a < 60 -> "$a min"
            a < 1440 -> "${Math.round(a / 60.0)} h"
            else -> "${Math.round(a / 1440.0)} d"
        }
    }

    /**
     * The small line under a Spectrum tab's name: what that page holds, at a glance. It used to be the
     * week of the semester and today's date on every tab; the week is on Day's strip. Courses: how many,
     * the timetable's week ("L12 T5 · 11 classes": each kind's hours by its initial), and what's new in their
     * folds (announcements for the user and marks not seen yet). When it last synced shows on pulling down.
     */
    fun summary(h: SpectrumHost, view: String): String {
        val c = h.ui.context
        // Settings: the app's version (who's signed in is on the page).
        if (view == "settings") return "Version ${Updater.installed(c).second}"
        if (!SpectrumStore.signedIn(c)) return "Not signed in"
        if (SpectrumStore.lastSync(c) == 0L) return "Not synced yet"
        val parts = when (view) {
            "due" -> {
                val now = System.currentTimeMillis()
                val (late, coming) = SpectrumStore.due(c).partition { it.optBoolean("overdue") || it.getLong("due") <= now }
                val next = coming.minOfOrNull { it.getLong("due") }
                listOfNotNull(
                    if (coming.isEmpty() && late.isEmpty()) "Nothing due" else coming.size.takeIf { it > 0 }?.let { "$it due" },
                    next?.let { "next in ${span(it).replace(" ", "")}" },
                    late.size.takeIf { it > 0 }?.let { "$it late" },
                ).take(3)
            }
            else -> {
                val classes = h.timetable.sessions
                listOfNotNull(
                    count(SpectrumStore.array(c, "courses").length(), "course"),
                    classes.takeIf { it.isNotEmpty() }?.let { "${hoursShort(it)} · ${it.size} ${if (it.size == 1) "class" else "classes"}" },
                    newCount(h).takeIf { it > 0 }?.let { "$it new" },
                )
            }
        }
        return parts.joinToString(" · ")
    }

    /** What's new in the Courses list's folds: the user's announcements not yet seen, and marks not yet seen (the Courses tab's badge). */
    fun newCount(h: SpectrumHost): Int {
        val c = h.ui.context
        val news = myNews(c).count { it.getInt("id").toString() !in h.seenNews }
        val marks = SpectrumStore.array(c, "grades").objects().count { !it.isNull("raw") && !SpectrumSync.isAttendance(it) && SpectrumSync.gradeKey(it) !in h.seenGrades }
        return news + marks
    }

    private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

    /** "Last synced 11:32" (today), "Last synced yesterday", "Last synced Mon 12 Oct", or not yet. */
    fun lastSynced(c: android.content.Context): String {
        val t = SpectrumStore.lastSync(c)
        if (t == 0L) return "Not synced yet"
        val label = dayLabel(t)
        return "Last synced ${if (label == "Today") hm(t) else if (label == "Yesterday") "yesterday" else label}"
    }

    private fun colorOf(h: Host, code: String) = h.timetable.courses.firstOrNull { it.code == code }?.color ?: 0xFF8F9AA9.toInt()

    /**
     * A course's name for display: the timetable's own name for a known code ("Computing
     * Mathematics I"), else Spectrum's without the leading code, in title case if it's all capitals.
     */
    private fun courseName(h: Host, name: String, code: String): String {
        h.timetable.courses.firstOrNull { it.code == code && code.isNotEmpty() && it.name != code }?.let { return it.name }
        val bare = if (code.isEmpty()) name else name.replace(Regex("""^\s*${Regex.escape(code)}\b[\s:|–-]*""", RegexOption.IGNORE_CASE), "").ifBlank { name }
        return if (bare.any { it.isLetter() } && bare == bare.uppercase()) MayaImport.titleCase(bare) else bare
    }

    private fun card(ui: Ui) = ui.column().apply {
        background = ui.shape(ui.p.surface, 18f, ui.p.line)
        setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18))
    }

    private fun button(ui: Ui, label: String, onClick: () -> Unit) = ui.text(label, 15f, ui.p.accentInk, ui.f.bodyBold).apply {
        background = ui.pressable(ui.shape(ui.p.accent, 12f), 12f)
        setPadding(ui.dp(18), ui.dp(11), ui.dp(18), ui.dp(11))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun link(ui: Ui, label: String, onClick: () -> Unit) = ui.text(label, 13f, ui.p.accentText, ui.f.bodySemi).apply {
        minHeight = ui.dp(48)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, ui.dp(16), 0)
        setOnClickListener { onClick() }
    }

    private fun connect(h: SpectrumHost, what: String) = card(h.ui).apply {
        val ui = h.ui
        addView(ui.text("Connect Spectrum", 20f, ui.p.text, ui.f.bodyBold))
        addView(ui.text("$what Sign in once with your SiswaMail. Your login stays on this phone, and the app only talks to spectrum.um.edu.my.", 14.5f, ui.p.muted), ui.wide(top = 6f, bottom = 16f))
        SpectrumStore.lastSignOut(ui.context)?.let { addView(ui.text("Signed out $it.", 13f, ui.p.faint), ui.wide(top = -8f, bottom = 14f)) }
        addView(button(ui, "Sign in to Spectrum") { h.signIn() })
    }

    /** A problem's box: a red tint on the card colour. */
    private fun <T : View> T.asError(ui: Ui) = apply {
        background = ui.shape(Palette.mix(0xFFF2645F.toInt(), ui.p.surface, 0.14f), 12f)
        setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
    }

    /** Opens or shuts the fold [key] (kept in [SpectrumHost.expanded] across redraws), showing or hiding [list] and turning [chevron]; true if open now. */
    private fun flip(h: SpectrumHost, key: String, list: View?, chevron: View): Boolean {
        val open = h.expanded.add(key) || !h.expanded.remove(key)
        list?.visibility = if (open) View.VISIBLE else View.GONE
        Motion.turn(chevron, open)
        return open
    }

    private fun problem(h: SpectrumHost, into: LinearLayout) {
        val ui = h.ui
        val error = SpectrumStore.lastError(ui.context) ?: return
        val box = ui.column().asError(ui).apply {
            addView(ui.text(error, 13.5f))
            if ("expired" in error) addView(link(ui, "Sign in again") { h.signIn() })
        }
        into.addView(box, ui.wide(bottom = 14f))
    }

    private fun backgroundTip(h: SpectrumHost, into: LinearLayout) {
        val ui = h.ui
        if (!SpectrumStore.flag(ui.context, "bgBlocked")) return
        into.addView(card(ui).apply {
            background = ui.shape(ui.p.surface, 18f, ui.p.accent)
            addView(ui.text("Alerts only arrive while the app is open", 17f, ui.p.text, ui.f.bodyBold))
            addView(ui.text("Your phone blocks ${ui.context.getString(R.string.app_name)} from using data in the background, so it can't check Spectrum for attendance, announcements or deadlines while it's closed. To fix it, turn on Background data on the page this opens.", 14.5f, ui.p.muted), ui.wide(top = 6f, bottom = 16f))
            addView(button(ui, "Open data settings") { h.openDataSettings() })
        }, ui.wide(bottom = 14f))
    }

    /** Waiting on Spectrum: the cow and the horse fighting over [text]. */
    private fun loading(ui: Ui, text: String) = ui.column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(ui.dp(8), ui.dp(28), ui.dp(8), ui.dp(28))
        addView(DuelView(ui).apply { loopWhileShown = true })
        addView(ui.text(text, 15f, ui.p.muted), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
    }

    /** What to show while a page has nothing: [done] once Spectrum has synced, else the loader. */
    private fun emptyOrLoading(ui: Ui, done: String): View =
        if (SpectrumStore.lastSync(ui.context) > 0) empty(ui, done) else loading(ui, "Syncing with Spectrum…")

    private fun empty(ui: Ui, text: String) = ui.text(text, 15f, ui.p.muted).apply {
        gravity = Gravity.CENTER
        setPadding(ui.dp(8), ui.dp(32), ui.dp(8), ui.dp(32))
    }

    // --- Due -------------------------------------------------------------------------------

    /**
     * What's due, as in redesign 1i (in the app's own fonts): open attendance as a band to tap, then
     * one ruled row per deadline, led by how long is left. Pull down to sync. A swipe left on a row
     * ([SwipeDismiss]), or a long press and its Dismiss, dismisses it: it goes from the list, the reminders
     * and the widget, into a Dismissed fold at the end, faded, where a long press brings it back. The long
     * press also shares it or adds it to Google Calendar ([dueMenu]).
     */
    fun due(
        h: SpectrumHost,
        dueItems: List<JSONObject> = SpectrumStore.array(h.ui.context, "due").objects(),
        sessions: List<JSONObject> = SpectrumStore.array(h.ui.context, "attendance").objects(),
    ): View {
        val ui = h.ui
        val p = ui.p
        val page = ui.column().apply { setPadding(0, ui.dp(6), 0, 0) }
        if (!SpectrumStore.signedIn(ui.context)) {
            page.addView(connect(h, "See what's due and get reminders 24 h and 2 h before."))
            return page
        }
        val now = System.currentTimeMillis()
        val gone = SpectrumStore.dismissedDue(ui.context)
        val (dismissed, items) = dueItems.sortedBy { it.getLong("due") }.partition { DueList.activityKey(it) in gone }
        problem(h, page)
        backgroundTip(h, page)
        attendance(h, page, sessions)
        if (items.isEmpty()) page.addView(emptyOrLoading(ui, if (dismissed.isEmpty()) "Nothing due on Spectrum right now." else "Nothing else due on Spectrum right now."))
        // Ruled inside only, as in 1i: lines between the rows and down the middle, none above or below.
        val rows = items.map { i -> dueRow(h, i, now, faded = false) }
        for ((n, row) in rows.withIndex()) {
            val line = if (n > 0) rule(ui).also(page::addView) else null
            lateinit var held: View
            fun dismiss() {
                SpectrumStore.dismissDue(ui.context, items[n], gone = true)
                Reminders.schedule(ui.context)
                TimetableWidget.updateAll(ui.context)
                // It folds away where it is (and the line that led to it, or the first row's line after
                // it); the page is then drawn again, with it under Dismissed.
                Motion.resize(held)
                held.visibility = View.GONE
                (line ?: (page.getChildAt(page.indexOfChild(held) + 1)?.takeIf { rows.size > 1 }))?.visibility = View.GONE
                held.postDelayed({ h.redraw() }, Motion.QUICK.duration + 60)
            }
            // Swiped left, or held and Dismiss tapped.
            held = SwipeDismiss.wrap(ui, row, ::dismiss)
            page.addView(held)
            row.setTag(R.id.tour, Tour.DUE)
            row.setOnLongClickListener { at ->
                val course = courseName(h, items[n].optString("course"), items[n].optString("code"))
                popMenu(ui, at, dueMenu(::dismiss, { SendOut.shareDue(ui.context, items[n], course) }) { SendOut.addDue(ui.context, items[n], course) })
                true
            }
        }
        if (dismissed.isNotEmpty()) page.addView(dismissedFold(h, dismissed, now), ui.wide(top = if (items.isEmpty()) 0f else 18f))
        return page
    }

    /** What a long press on a deadline offers. */
    fun dueMenu(dismiss: () -> Unit, share: () -> Unit, add: () -> Unit) =
        listOf(Choice(R.drawable.ic_close, "Dismiss", dismiss), Choice(R.drawable.ic_share, "Share", share), Choice(R.drawable.ic_calendar, "Add to Google Calendar", add))

    /** The deadlines dismissed from Due, folded under "Dismissed · 2": faded rows a long press brings back. */
    private fun dismissedFold(h: SpectrumHost, items: List<JSONObject>, now: Long): View {
        val ui = h.ui
        val p = ui.p
        val key = "due-dismissed"
        val shown = key in h.expanded
        val chevron = Motion.chevron(ui, shown, p.faint)
        val list = ui.column().apply { visibility = if (shown) View.VISIBLE else View.GONE }
        for ((n, i) in items.withIndex()) {
            if (n > 0) list.addView(rule(ui))
            list.addView(dueRow(h, i, now, faded = true).apply {
                setOnLongClickListener { at ->
                    popMenu(ui, at, listOf(Choice(R.drawable.ic_repeat, "Bring back") {
                        SpectrumStore.dismissDue(ui.context, i, gone = false)
                        Reminders.schedule(ui.context)
                        TimetableWidget.updateAll(ui.context)
                        h.redraw()
                    }))
                    true
                }
            })
        }
        val head = ui.row(gap = 8f).apply {
            minimumHeight = ui.dp(48)
            background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
            addView(ui.label("Dismissed · ${items.size}", p.muted, 10.5f), ui.grow())
            addView(chevron, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)))
            contentDescription = "${items.size} dismissed. Long press one to bring it back."
            setOnClickListener {
                Motion.resize(this)
                flip(h, key, list, chevron)
            }
        }
        return ui.column().apply {
            addView(head)
            addView(list)
        }
    }

    /** One deadline's row: how long is left, large, and when; then its course code, its name and the course's name. [faded]: dismissed. */
    private fun dueRow(h: SpectrumHost, i: JSONObject, now: Long, faded: Boolean): LinearLayout {
        val ui = h.ui
        val p = ui.p
        val due = i.getLong("due")
        val overdue = i.optBoolean("overdue") || due <= now
        val code = i.optString("code")
        val color = when {
            overdue -> LATE
            due - now < 24 * 3_600_000L -> p.accentText
            else -> p.text
        }
        val row = ui.row().apply {
            background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
            isHapticFeedbackEnabled = false // the menu's own vibration instead
            if (faded) alpha = 0.45f
            setOnClickListener { h.openUrl(i.optString("url")) }
        }
        // Left: how long is left, as large as the cell's width allows, and when it's due, centred in the
        // cell's height.
        row.addView(ui.column().apply {
            setPadding(0, ui.dp(14), ui.dp(4), ui.dp(14))
            addView(countdown(ui, if (overdue) "Late" else span(due), color, ui.dp(76)))
            addView(ui.text(whenDue(due), 11f, p.muted, ui.f.mono), ui.wide(top = 4f))
        // Wrapping its content so the row grows to fit it, and centred when the other side is taller.
        }, LinearLayout.LayoutParams(ui.dp(80), ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_VERTICAL })
        row.addView(View(ui.context).apply { setBackgroundColor(p.line) }, LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT))
        // Right: course, name, and what kind of activity it is.
        row.addView(ui.column().apply {
            setPadding(ui.dp(16), ui.dp(14), 0, ui.dp(14))
            addView(ui.row(gap = 7f).apply {
                addView(View(ui.context).apply { background = ui.shape(colorOf(h, code), 99f) }, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)))
                addView(ui.text(code.ifEmpty { "Spectrum" }, 15f, p.courseText(colorOf(h, code)), ui.f.monoBold))
            })
            addView(ui.text(i.optString("name"), 16f, p.text, ui.f.bodySemi), ui.wide(top = 4f))
            courseName(h, i.optString("course"), code).takeIf { it.isNotBlank() }?.let { addView(ui.text(it, 12.5f, p.muted), ui.wide(top = 2f)) }
        }, ui.grow())
        return row
    }

    /**
     * "1d", "12h", "40min" or "Late" in the display face, number and unit the same size, as large as fills
     * [width]: "1d" about 90sp, "40min" about 34sp. (With the unit at half size, "d" was too small.)
     */
    private fun countdown(ui: Ui, text: String, color: Int, width: Int): View {
        val label = text.replace(" ", "")
        // 96% of the width, on one line: sized to the exact width, "1d" broke into "1" and "d".
        return ui.text(label, 34f, color, ui.f.sign).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize * width * 0.96f / paint.measureText(label))
            maxLines = 1
        }
    }

    const val LATE = 0xFFE5534B.toInt()

    /** When a deadline is: "today 23:59", "Wed 17:00" within the week, else "26 Oct". */
    private fun whenDue(ms: Long): String {
        val days = Math.round((startOfDay(ms) - startOfDay(System.currentTimeMillis())) / 86_400_000.0)
        val d = Calendar.getInstance().apply { timeInMillis = ms }
        return when {
            days == 0L -> "today ${hm(ms)}"
            days in -6..6 -> "${DAY_SHORT[d.get(Calendar.DAY_OF_WEEK) - 1]} ${hm(ms)}"
            else -> "${d.get(Calendar.DAY_OF_MONTH)} ${MONTHS[d.get(Calendar.MONTH)]}"
        }
    }

    /**
     * Attendance sessions open now or starting within 3 hours, as 1i's band: yellow while one is open
     * to mark, plain before it opens. One that isn't in Spectrum's calendar (`listed: false`) is the
     * attendance page of the user's class: it may or may not be open.
     */
    private fun attendance(h: SpectrumHost, into: LinearLayout, sessions: List<JSONObject>) {
        val ui = h.ui
        val p = ui.p
        val now = System.currentTimeMillis()
        var bands = 0
        for (a in sessions) {
            val start = a.getLong("start")
            val end = a.getLong("end")
            if (end <= now || start - now >= 3 * 3_600_000L) continue
            val live = start <= now
            val listed = a.optBoolean("listed", true)
            val open = live && listed
            val code = a.optString("code")
            // "WIX2001 lecture": the timetable's class at that time, if there is one.
            val at = Calendar.getInstance().apply { timeInMillis = start }
            val from = at.get(Calendar.HOUR_OF_DAY) * 60 + at.get(Calendar.MINUTE)
            val to = from + ((end - start) / 60_000L).toInt()
            val session = h.timetable.day(at.get(Calendar.DAY_OF_WEEK) - 1).firstOrNull { it.course.code == code && it.start < to && it.end > from }
            val what = listOfNotNull(code.ifEmpty { null }, session?.type?.lowercase()).joinToString(" ").ifEmpty { a.optString("name") }
            val ink = if (open) p.accentInk else p.text
            val band = ui.row(gap = 12f).apply {
                background = ui.pressable(if (open) ui.shape(p.accent, 16f) else ui.shape(p.surface, 16f, p.line), 16f)
                setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
                contentDescription = "${a.optString("name")}. Opens the attendance page."
                setOnClickListener { h.openUrl(a.optString("url")) }
            }
            band.addView(ui.column().apply {
                addView(ui.label(
                    when {
                        !listed -> "Attendance · class ${if (live) "until ${hm(end)}" else "at ${hm(start)}"}"
                        live -> "Attendance open · until ${hm(end)}"
                        else -> "Attendance at ${hm(start)} · ${rel(start)}"
                    },
                    if (open) ink else p.accentText, 11f,
                ))
                addView(ui.text(if (open) "Mark $what" else if (!listed) "Check $what" else what.replaceFirstChar { it.uppercase() }, 26f, ink, ui.f.sign).apply { setLineSpacing(0f, 1f) }, ui.wide(top = 4f))
                if (!listed) addView(ui.text("Spectrum's calendar doesn't list today's session: tap to check your class's attendance page.", 13f, p.muted), ui.wide(top = 4f))
            }, ui.grow())
            band.addView(ui.icon(R.drawable.ic_arrow, ink, 28f))
            into.addView(band, ui.wide(top = 12f))
            bands++
        }
        if (bands > 0) into.addView(ui.space(h = ui.dp(12)))
    }

    fun openAttendance(context: android.content.Context): Int {
        val now = System.currentTimeMillis()
        return SpectrumStore.array(context, "attendance").objects().count {
            it.getLong("start") <= now && it.getLong("end") > now && it.optBoolean("listed", true)
        }
    }

    // --- Grades (in each course's fold on the Courses list) --------------------------------

    /**
     * Grade items not marked yet, folded under [head] (a row; the chevron goes at its end). Tapping
     * the row opens the list in place; an item with a Spectrum page opens it.
     */
    private fun unmarked(h: SpectrumHost, head: LinearLayout, items: List<JSONObject>, key: String): View {
        val ui = h.ui
        val p = ui.p
        val shown = key in h.expanded
        val chevron = Motion.chevron(ui, shown)
        // A 16dp box: turned on its side the 8×16 chevron is 16dp wide, and the row ends right at it.
        head.addView(chevron, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)).apply { marginStart = ui.dp(6) })
        val list = ui.column().apply { visibility = if (shown) View.VISIBLE else View.GONE }
        for (g in items) {
            val url = g.optString("url")
            list.addView(ui.row(gap = 10f).apply {
                minimumHeight = ui.dp(44)
                // Set in under "Not marked yet".
                setPadding(ui.dp(12), ui.dp(8), 0, ui.dp(8))
                addView(ui.text(g.optString("name"), 14f, p.text), ui.grow())
                g.optString("kind").takeIf { it.isNotEmpty() }?.let { addView(ui.text(it, 12.5f, p.muted)) }
                if (url.isNotEmpty()) {
                    background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
                    contentDescription = "${g.optString("name")}, not marked yet. Opens it on Spectrum."
                    addView(ui.icon(R.drawable.ic_chevron, p.faint).apply { layoutParams = LinearLayout.LayoutParams(ui.dp(8), ui.dp(16)) })
                    setOnClickListener { h.openUrl(url) }
                }
            })
        }
        head.background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
        head.setOnClickListener {
            Motion.resize(head)
            flip(h, key, list, chevron)
        }
        return ui.column().apply {
            addView(head)
            addView(list)
        }
    }

    private fun rule(ui: Ui) = View(ui.context).apply {
        setBackgroundColor(ui.p.line)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    /**
     * One course's marks as in 1j, in its fold on the Courses list: how many items are marked, then a card
     * per mark, newest first, tagged NEW until seen, then the course total and what's still to be marked.
     */
    private fun courseMarks(h: SpectrumHost, items: List<JSONObject>): View {
        val ui = h.ui
        val p = ui.p
        val first = items.first()
        val code = first.optString("code")
        val box = ui.column()
        val marks = items.filter { !it.isNull("raw") && !it.optBoolean("total") }.sortedByDescending { it.getLong("gradedAt") }
        val total = items.firstOrNull { it.optBoolean("total") && !it.isNull("raw") }
        val count = items.count { !it.optBoolean("total") }
        box.addView(ui.text(if (marks.isEmpty()) "No marks released yet: when a lecturer releases one, it shows here and you get a notification." else "${marks.size} of $count marked", 13f, p.muted), ui.wide(top = 6f))
        for (g in marks) {
            val isNew = SpectrumSync.gradeKey(g) !in h.seenGrades
            val item = ui.column().apply {
                background = ui.pressable(ui.shape(p.surface, 14f, p.line), 14f)
                setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
                g.optString("url").takeIf { it.isNotEmpty() }?.let { url -> setOnClickListener { h.openUrl(url) } }
            }
            val row = ui.row(gap = 12f)
            row.addView(ui.column().apply {
                addView(ui.row(gap = 8f).apply {
                    addView(ui.text(g.optString("name"), 15f, p.text, ui.f.bodySemi), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).takeIf { !isNew } ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f))
                    if (isNew) addView(ui.chip("New", p.accent, p.accentInk).apply { setPadding(ui.dp(6), ui.dp(1), ui.dp(6), ui.dp(1)) })
                })
                val markedOn = g.getLong("gradedAt").takeIf { it > 0 }?.let { dayLabel(it) }?.let { d -> "marked ${if (d in setOf("Today", "Yesterday")) d.lowercase() else d}" }
                addView(ui.text(listOfNotNull(g.optString("kind").ifEmpty { null }, markedOn).joinToString(" · "), 12.5f, p.muted), ui.wide(top = 2f))
            }, ui.grow())
            val word = g.optString("word")
            if (word.isNotEmpty()) {
                row.addView(ui.text(word, 22f, p.accentText, ui.f.sign))
            } else {
                // The mark and its maximum share a baseline.
                row.addView(ui.row(gap = 3f, center = false).apply {
                    addView(ui.text(SpectrumSync.num(g.getDouble("raw")), 28f, p.accentText, ui.f.sign))
                    addView(ui.text("/ ${SpectrumSync.num(g.optDouble("max"))}", 12f, p.muted, ui.f.mono))
                })
            }
            item.addView(row)
            val feedback = g.optString("feedback")
            if (hasContent(feedback)) item.addView(RichText.view(h, feedback, "g${g.getInt("id")}", code.ifEmpty { "Spectrum" }, 3, 13.5f, p.muted, h.expanded), ui.wide(top = 6f))
            box.addView(item, ui.wide(top = 8f))
        }
        total?.let { box.addView(ui.text("Course total ${SpectrumSync.markText(it)}", 12.5f, p.muted), ui.wide(top = 8f)) }
        val left = items.filter { it.isNull("raw") && !it.optBoolean("total") }
        if (left.isNotEmpty()) {
            val head = ui.row().apply {
                setPadding(0, ui.dp(10), 0, ui.dp(10))
                addView(ui.text("Not marked yet · ${left.size} ${if (left.size == 1) "item" else "items"}", 12.5f, p.muted), ui.grow())
            }
            box.addView(unmarked(h, head, left, "unmarked-${first.getInt("courseId")}"), ui.wide(top = if (total == null) 2f else 0f))
        }
        return box
    }

    // --- News (in each course's fold on the Courses list) ----------------------------------

    /** The announcements for the user (not those for other occurrences only), newest first. */
    private fun myNews(c: android.content.Context) = SpectrumStore.array(c, "news").objects().filter { it.optBoolean("forMe", true) }.sortedByDescending { it.getLong("time") }

    private fun newChip(ui: Ui) = ui.chip("New", ui.p.accent, ui.p.accentInk).apply { setPadding(ui.dp(6), ui.dp(1), ui.dp(6), ui.dp(1)) }

    /** "NEW ··· Today 09:12": a post's first line, in its course's fold; [extra] goes at the end (a row's chevron). */
    private fun newsTop(h: SpectrumHost, a: JSONObject, size: Float, extra: View? = null) = h.ui.row(gap = 8f).apply {
        val ui = h.ui
        if (a.getInt("id").toString() !in h.seenNews) addView(newChip(ui))
        addView(ui.space(), ui.spacer())
        addView(ui.text("${dayLabel(a.getLong("time"))} ${hm(a.getLong("time"))}", size, ui.p.muted, ui.f.mono))
        extra?.let { addView(it) }
    }

    /** Who posted, and where when it isn't the course's Announcements forum: "Dr Lee · Announcement OCC 4". */
    private fun author(a: JSONObject) = listOf(a.optString("author").replace(TRAILING_DOT, ""), a.optString("forum"), if (a.optString("code").isEmpty()) a.optString("course") else "")
        .filter { it.isNotBlank() }.joinToString(" · ")

    /**
     * A post's text and files. The text is selectable, as course pages' is: a long press picks words, and
     * Android's menu over them copies or shares them (Select all, for the whole post).
     */
    private fun newsBody(h: SpectrumHost, a: JSONObject, into: LinearLayout) {
        val ui = h.ui
        val code = a.optString("code")
        // An opened post shows all of its text: tapping the row was the "show more".
        into.addView(RichText.view(h, a.optString("html"), "n${a.getInt("id")}", code.ifEmpty { "Spectrum" }, 0, expanded = h.expanded, selectable = true), ui.wide(top = 8f))
        for (f in a.optJSONArray("attachments")?.objects().orEmpty()) into.addView(fileButton(h, f, code), ui.wide(top = 8f))
        a.optInt("replies").takeIf { it > 0 }?.let { into.addView(newsReplies(h, a, it), ui.wide(top = 8f)) }
    }

    /** "2 replies" under a post: opens them in place, read from Spectrum each time they're opened. */
    private fun newsReplies(h: SpectrumHost, a: JSONObject, count: Int): View {
        val ui = h.ui
        val id = a.getInt("id")
        val key = "news-replies-$id"
        val list = ui.column().apply { setPadding(ui.dp(14), 0, 0, 0) }
        val chevron = Motion.chevron(ui, key in h.expanded)
        fun show(got: Result<List<JSONObject>>) {
            list.removeAllViews()
            val replies = got.getOrNull()
            if (replies == null) {
                list.addView(ui.text("Couldn't read the replies. Check your connection, then open them again.", 14f, ui.p.muted), ui.wide(top = 8f))
                return
            }
            if (replies.isEmpty()) list.addView(ui.text("The replies are no longer there.", 14f, ui.p.muted), ui.wide(top = 8f))
            for ((n, r) in replies.withIndex()) {
                if (n > 0) list.addView(rule(ui), ui.wide(top = 12f))
                val code = a.optString("code").ifEmpty { "Spectrum" }
                list.addView(ui.text("${r.optString("author").replace(TRAILING_DOT, "")} · ${dayLabel(r.getLong("time"))} ${hm(r.getLong("time"))}", 12.5f, ui.p.muted), ui.wide(top = 12f))
                list.addView(RichText.view(h, r.optString("html"), "r${r.getInt("id")}", code, 0, 15f, expanded = h.expanded, selectable = true), ui.wide(top = 4f))
                for (f in r.optJSONArray("attachments")?.objects().orEmpty()) list.addView(fileButton(h, f, code), ui.wide(top = 8f))
            }
        }
        fun load() {
            list.removeAllViews()
            list.addView(ui.text("Reading the replies…", 14f, ui.p.muted), ui.wide(top = 8f))
            val c = ui.context.applicationContext
            kotlin.concurrent.thread {
                val got = runCatching { SpectrumSync.replies(c, id) }
                list.post { show(got) }
            }
        }
        lateinit var button: LinearLayout
        button = moduleButton(ui, R.drawable.ic_module, if (count == 1) "1 reply" else "$count replies", "") {
            Motion.resize(button)
            if (flip(h, key, list, chevron)) load()
        }
        button.addView(chevron, LinearLayout.LayoutParams(ui.dp(8), ui.dp(16)))
        list.visibility = if (key in h.expanded) View.VISIBLE else View.GONE
        if (key in h.expanded) load()
        return ui.column().apply {
            addView(button)
            addView(list)
        }
    }

    /**
     * A post as a ruled row: when, subject and author; tapping it opens its text and files in place, and a long
     * press shares it or adds it to Google Calendar ([SendOut]).
     */
    private fun newsRow(h: SpectrumHost, a: JSONObject): View {
        val ui = h.ui
        val key = "news-open-${a.getInt("id")}"
        val shown = key in h.expanded
        val chevron = Motion.chevron(ui, shown, ui.p.faint)
        val body = ui.column().apply { visibility = if (shown) View.VISIBLE else View.GONE }
        newsBody(h, a, body)
        val head = ui.column().apply {
            setPadding(0, ui.dp(14), 0, ui.dp(14))
            background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
            addView(newsTop(h, a, 11f, chevron.apply { layoutParams = LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)) }))
            // Bold and large, as 1m's rows.
            addView(ui.text(a.optString("subject"), 19f, ui.p.text, ui.f.bodyBold).apply { setLineSpacing(0f, 1.15f) }, ui.wide(top = 4f))
            author(a).takeIf { it.isNotEmpty() }?.let { addView(ui.text(it, 12.5f, ui.p.muted), ui.wide(top = 2f)) }
            setOnClickListener {
                Motion.resize(this)
                val open = h.expanded.add(key) || !h.expanded.remove(key)
                body.visibility = if (open) View.VISIBLE else View.GONE
                Motion.turn(chevron, open)
            }
            isHapticFeedbackEnabled = false // the menu's own vibration instead
            setOnLongClickListener { at ->
                val course = courseName(h, a.optString("course"), a.optString("code"))
                popMenu(ui, at, listOf(
                    Choice(R.drawable.ic_share, "Share") { SendOut.shareNews(ui.context, a, course) },
                    Choice(R.drawable.ic_calendar, "Add to Google Calendar") { SendOut.addNews(ui.context, a, course) },
                ))
                true
            }
        }
        return ui.column().apply {
            addView(head)
            addView(body.apply { setPadding(0, 0, 0, ui.dp(14)) })
        }
    }

    // --- Courses ---------------------------------------------------------------------------

    /** Course [id]'s fold of news and grades on the Courses list: its key in [SpectrumHost.expanded]. */
    fun foldKey(id: Int) = "course-fold-$id"

    /** The user's occurrence in [code]: their Spectrum group or their choice, else the timetable's; 0 unknown. */
    private fun myOcc(h: SpectrumHost, occurrences: JSONObject, code: String) =
        occurrences.optInt(code).takeIf { it > 0 } ?: h.timetable.courses.firstOrNull { it.code == code }?.occ ?: 0

    /**
     * The courses, as in redesign 1n: a plain ruled list (dot, code and occurrence, name), each opening
     * its course page. The end of each row, past a short line, opens the course's news and then its grades
     * in place ([courseEntry]); Grades and News were tabs of their own. Only what's for the user's
     * occurrence: announcements for other occurrences only, and their unmarked items, are left out. The
     * account, imports and other settings are in the Settings tab. Pull to sync.
     */
    fun courses(h: SpectrumHost, gradeItems: List<JSONObject> = SpectrumStore.array(h.ui.context, "grades").objects()): View {
        val ui = h.ui
        val page = ui.column().apply { setPadding(0, ui.dp(6), 0, 0) }
        if (!SpectrumStore.signedIn(ui.context)) {
            page.addView(connect(h, "Read each course page, its announcements and your marks, and open its slides and notes in one tap."))
            return page
        }
        val courses = SpectrumStore.array(ui.context, "courses").objects()
        h.openCourse?.let { id -> courses.firstOrNull { it.getInt("id") == id }?.let { return coursePage(h, it) } }
        problem(h, page)
        backgroundTip(h, page)
        if (courses.isEmpty()) page.addView(emptyOrLoading(ui, "No current courses found on Spectrum."))
        val occurrences = SpectrumStore.occurrences(ui.context)
        val news = myNews(ui.context).groupBy { it.getInt("courseId") }
        val marks = CourseUpdates.marksNow(ui.context)
        // Attendance is in Due; unmarked items named for other occurrences are other groups' submissions.
        val grades = gradeItems.filter { g ->
            !SpectrumSync.isAttendance(g) && !(g.isNull("raw") && AttendanceMatch.othersOnly(g.optString("name"), myOcc(h, occurrences, g.optString("code"))))
        }.groupBy { it.getInt("courseId") }
        // Ruled inside only: a line between courses, none above the first or below the last.
        for ((n, c) in courses.withIndex()) {
            if (n > 0) page.addView(rule(ui))
            val id = c.getInt("id")
            val code = c.optString("code")
            page.addView(courseEntry(h, c, code, myOcc(h, occurrences, code).takeIf { it > 0 }, news[id].orEmpty(), grades[id].orEmpty(), CourseUpdates.unopened(marks, id)))
        }
        return page
    }

    /**
     * A course on the Courses list. Its row opens the course page; the end of it, past a short line (a
     * count of what's new over a chevron), opens the course's announcements and then its marks in place
     * under it, built the first time it's opened. Opening it marks what's new there as seen. [newOnPage]:
     * a New on the row, for what's new on the course page ([CourseUpdates]).
     */
    private fun courseEntry(h: SpectrumHost, c: JSONObject, code: String, occ: Int?, news: List<JSONObject>, grades: List<JSONObject>, newOnPage: Boolean): View {
        val ui = h.ui
        val p = ui.p
        val id = c.getInt("id")
        val key = foldKey(id)
        val name = courseName(h, c.optString("name"), code)
        val freshNews = news.map { it.getInt("id").toString() }.filter { it !in h.seenNews }
        val freshMarks = grades.filter { !it.isNull("raw") }.map(SpectrumSync::gradeKey).filter { it !in h.seenGrades }
        val fresh = freshNews.size + freshMarks.size
        val body = courseRow(h, code, name, occ, if (newOnPage) newChip(ui) else null).apply {
            background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
            contentDescription = "$code, $name.${if (newOnPage) " Something new on its page." else ""} Opens the course page."
            setOnClickListener { Haptics.tick(this); h.openCourse = id; h.render() }
            setTag(R.id.tour, Tour.COURSE)
        }
        val chevron = Motion.chevron(ui, key in h.expanded, p.faint)
        val toggle = ui.column().apply {
            gravity = Gravity.CENTER
            background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
            contentDescription = "$code announcements and marks${if (fresh > 0) ", $fresh new" else ""}"
            if (fresh > 0) addView(ui.chip(fresh.toString(), p.accent, p.accentInk).apply { setPadding(ui.dp(6), ui.dp(1), ui.dp(6), ui.dp(1)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(6) })
            addView(chevron, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)))
            setTag(R.id.tour, Tour.FOLD)
        }
        // In line with the course's name (after its 12dp dot and 12dp gap). Built once, then moved into each redraw
        // while it would show the same: the saved news and marks (the same objects until a sync saves new
        // ones), which of them are new, and the theme. Building an open one took ~4 ms (6 Nov 2026).
        val from = listOf(news, grades, freshNews, freshMarks)
        val fold = h.folds[id]?.takeIf { it.ui === ui && it.from == from }?.view?.also { (it.parent as? ViewGroup)?.removeView(it) }
            ?: ui.column().apply { setPadding(ui.dp(24), 0, 0, ui.dp(16)) }
        h.folds[id] = Fold(ui, from, fold)
        fold.setTag(R.id.tour, Tour.NEWS)
        fun open(now: Boolean) {
            if (fold.childCount == 0) courseFold(h, fold, news, grades)
            fold.visibility = if (now) View.VISIBLE else View.GONE
            if (now) h.markSeen(freshNews, freshMarks)
        }
        if (key in h.expanded) open(true) else fold.visibility = View.GONE
        toggle.setOnClickListener {
            Haptics.tick(toggle)
            Motion.resize(toggle)
            open(flip(h, key, null, chevron))
        }
        return ui.column().apply {
            addView(ui.row().apply {
                addView(body, ui.grow())
                addView(View(ui.context).apply { setBackgroundColor(p.line) }, LinearLayout.LayoutParams(1, ui.dp(32)))
                addView(toggle, LinearLayout.LayoutParams(ui.dp(56), ViewGroup.LayoutParams.MATCH_PARENT))
            })
            addView(fold)
        }
    }

    /** A course's fold on the Courses list as built, and what it was built from ([courseEntry]). */
    class Fold(val ui: Ui, val from: List<Any>, val view: LinearLayout)

    /** A course's fold: its announcements for the user (as News showed them), then its marks (as Grades did). */
    private fun courseFold(h: SpectrumHost, into: LinearLayout, news: List<JSONObject>, grades: List<JSONObject>) {
        val ui = h.ui
        val p = ui.p
        into.addView(ui.label("News", p.muted, 10.5f), ui.wide(top = 2f))
        if (news.isEmpty()) into.addView(ui.text("No announcements for you in the past month.", 14f, p.muted), ui.wide(top = 8f, bottom = 4f))
        for ((n, a) in news.withIndex()) {
            if (n > 0) into.addView(rule(ui))
            into.addView(newsRow(h, a))
        }
        into.addView(ui.label("Grades", p.muted, 10.5f), ui.wide(top = 18f))
        if (grades.none { !it.optBoolean("total") }) into.addView(ui.text("Spectrum lists no grade items for this course.", 14f, p.muted), ui.wide(top = 8f))
        else into.addView(courseMarks(h, grades))
    }

    /** A course as the Courses list shows it: its colour dot, the code and occurrence, the full name under them, and [end] at the end. */
    private fun courseRow(h: SpectrumHost, code: String, name: String, occ: Int?, end: View?): LinearLayout {
        val ui = h.ui
        val p = ui.p
        return ui.row(gap = 12f).apply {
            minimumHeight = ui.dp(64)
            setPadding(0, ui.dp(13), 0, ui.dp(13))
            addView(View(ui.context).apply { background = ui.shape(colorOf(h, code), 99f) }, LinearLayout.LayoutParams(ui.dp(12), ui.dp(12)))
            addView(ui.column().apply {
                if (code.isNotEmpty()) addView(ui.row().apply {
                    addView(ui.text(code, 13f, p.courseText(colorOf(h, code)), ui.f.monoBold))
                    occ?.let { addView(ui.text(" · Occ $it", 13f, p.faint, ui.f.mono)) }
                })
                addView(ui.text(name, 17f, p.text, ui.f.bodySemi), ui.wide(top = 3f))
            }, ui.grow())
            end?.let(::addView)
        }
    }

    /** The signed-in student's name as Spectrum gives it, in title case when Spectrum shouts it. */
    fun accountName(c: android.content.Context): String =
        SpectrumStore.name(c).replace(TRAILING_DOT, "").let { if (it == it.uppercase()) MayaImport.titleCase(it) else it }

    /**
     * A course page, arranged as Spectrum's own page is in a browser ([CourseOutline]): the sections in
     * order, subsections and Flexible sections' inner sections set in where they sit, and a section Spectrum
     * shows as a link or a card (one section per page) as a card opening a page of its own ([SpectrumHost.openSection]).
     * A tap on a section's heading folds it to the heading, or opens it again; the Sections tab on the left
     * edge lists them all ([SectionsPanel]).
     */
    private fun coursePage(h: SpectrumHost, c: JSONObject): View {
        val ui = h.ui
        val p = ui.p
        val id = c.getInt("id")
        val code = c.optString("code")
        val color = colorOf(h, code)
        val page = ui.column()
        val course = h.courseContents(id)
        CourseUpdates.openPage(ui.context, id, course)
        val top = course?.let(CourseOutline::build).orEmpty()
        val folder = code.ifEmpty { "Spectrum" }
        // The course code's line, with a button to what's new on the page when there is something ([jumpToNew]).
        fun codeLine(code: View, fresh: Int, onPage: () -> View) = ui.row(gap = 12f).apply {
            addView(code, ui.grow())
            if (fresh > 0) addView(newButton(h, fresh, onPage))
        }
        h.openSection?.let { CourseOutline.find(top, it) }?.let { node ->
            // A section's own page: the course code over its name, then all of it.
            val body = sectionBody(h, node, folder, 0, "p${node.id}")
            page.addView(ui.column().apply {
                setPadding(0, ui.dp(18), 0, ui.dp(12))
                addView(codeLine(ui.text((code.ifEmpty { "Course" }).uppercase(), 15f, p.courseText(color), ui.f.monoBold), freshIn(node)) { body })
                addView(ui.text(node.name, 26f, p.text, ui.f.bodyBold).apply { RichText.selectable(this) }, ui.wide(top = 4f))
            })
            page.addView(body)
            // Opened by the button: on to the first new thing on it.
            if (jumpOnOpen) {
                jumpOnOpen = false
                page.post { jumpToNew(h, body, 0, emptyMap()) }
            }
            return page
        }
        jumpOnOpen = false
        // Each top section's body, by what opens it again when it's folded to its heading (for the New button).
        val unfold = HashMap<View, () -> Unit>()
        val holder = ui.column().apply { tag = unfold }
        page.addView(ui.column().apply {
            setPadding(0, ui.dp(18), 0, ui.dp(14))
            addView(codeLine(ui.text((code.ifEmpty { "Course" }).uppercase(), 38f, p.courseText(color), ui.f.sign), top.sumOf(::freshIn)) { holder })
            addView(ui.text(courseName(h, c.optString("name"), code), 20f, p.text, ui.f.bodyBold).apply { RichText.selectable(this) }, ui.wide(top = 6f))
            hoursLine(h, code)?.let { addView(it, ui.wide(top = 4f)) }
        })
        h.courseError(id)?.let {
            page.addView(ui.text(it, 13.5f).asError(ui))
            return page
        }
        if (course == null) {
            page.addView(loading(ui, "Loading the course page…"))
            return page
        }
        // Each top section in a box of its own, so a pin can move it to the top: pinned ones come first (in
        // the order pinned), under "Pinned", then the rest in Spectrum's order.
        val boxes = LinkedHashMap<String, LinearLayout>()
        val pins = SpectrumStore.pinnedSections(ui.context, id).toMutableList()
        val pinnedLabel = ui.label("Pinned", p.muted, 10.5f)
        val restLabel = ui.label("Other sections", p.muted, 10.5f)
        // For the Sections panel: each top section, and the keys in expanded of those folded to their heading.
        val entries = ArrayList<SectionsPanel.Entry>()
        val foldKeys = ArrayList<String>()
        fun arrange() {
            holder.removeAllViews()
            val pinned = pins.filter { it in boxes }
            if (pinned.isNotEmpty()) holder.addView(pinnedLabel, ui.wide(top = 18f, bottom = -12f))
            for (k in pinned) holder.addView(boxes.getValue(k))
            if (pinned.isNotEmpty() && boxes.size > pinned.size) holder.addView(restLabel, ui.wide(top = 30f, bottom = -12f))
            for ((k, box) in boxes) if (k !in pinned) holder.addView(box)
        }
        for (node in top) {
            val sectionKey = node.id.toString()
            val box = ui.column()
            boxes[sectionKey] = box
            val name = node.name
            val mark = ui.icon(R.drawable.ic_pin_on, p.accentText, 16f).apply {
                visibility = if (sectionKey in pins) View.VISIBLE else View.GONE
                contentDescription = "Pinned"
            }
            // A long press on a section's name (or its card) offers to pin it, or unpin it; a pinned one has a pin.
            fun pinnable(head: View) = head.setOnLongClickListener { at ->
                val pinned = sectionKey in pins
                pinMenu(ui, at, pinned) {
                    Motion.resize(holder)
                    pins.remove(sectionKey)
                    if (!pinned) pins += sectionKey
                    SpectrumStore.pinSection(ui.context, id, sectionKey, !pinned)
                    mark.visibility = if (pinned) View.GONE else View.VISIBLE
                    if (!pinned) Motion.pop(mark, 0.3f)
                    arrange()
                }
                true
            }
            if (node.link) {
                box.addView(sectionCard(h, node, folder, mark = mark).also(::pinnable), ui.wide(top = 10f))
                entries += SectionsPanel.Entry(node, { sectionKey in pins }) { h.showSection(node.id) }
                continue
            }
            val body = sectionBody(h, node, folder, 0, "s$id-${node.id}")
            // Flexible sections leaves the first section's name off unless the course shows it. A named section
            // folds to its heading with a tap (a long press pins it).
            val shut = "shut-$id-${node.id}"
            var fold: ((Boolean) -> Unit)? = null
            if (node.number > 0 || course.optBoolean("section0title", true)) {
                val chevron = Motion.chevron(ui, shut !in h.expanded, p.faint)
                lateinit var head: LinearLayout
                fun setOpen(open: Boolean) {
                    if (open == (body.visibility == View.VISIBLE)) return
                    Motion.resize(head)
                    if (open) h.expanded.remove(shut) else h.expanded.add(shut)
                    body.visibility = if (open) View.VISIBLE else View.GONE
                    Motion.turn(chevron, open)
                    head.contentDescription = "$name, ${if (open) "open" else "folded"}. Tap to ${if (open) "fold" else "open"} it; long press to pin or unpin it."
                }
                head = sectionName(ui, node, 0).apply {
                    minimumHeight = ui.dp(48)
                    addView(mark)
                    addView(chevron, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)))
                    background = ui.pressable(ui.shape(Color.TRANSPARENT, 8f), 8f)
                    isHapticFeedbackEnabled = false // the pin menu's own vibration instead
                    contentDescription = "$name, ${if (shut in h.expanded) "folded" else "open"}. Tap to ${if (shut in h.expanded) "open" else "fold"} it; long press to pin or unpin it."
                    setOnClickListener { Haptics.tick(this); setOpen(body.visibility != View.VISIBLE) }
                    pinnable(this)
                }
                box.addView(head, ui.wide(top = 14f, bottom = -2f))
                fold = ::setOpen
                unfold[body] = { setOpen(true) }
                foldKeys += shut
                if (shut in h.expanded) body.visibility = View.GONE
            }
            box.addView(body)
            entries += SectionsPanel.Entry(node, { sectionKey in pins }) {
                fold?.invoke(true)
                // Once it's laid out open.
                box.post { h.scrollTo(box) }
            }
        }
        arrange()
        page.addView(holder)
        // The Sections tab, for a page with more than one section.
        if (entries.size > 1) h.sectionsTab {
            SectionsPanel.show(ui, code, color, entries, foldKeys.size, foldKeys.count { it in h.expanded }) { foldEvery ->
                if (foldEvery) h.expanded.addAll(foldKeys) else h.expanded.removeAll(foldKeys.toSet())
                h.redraw()
            }
        }
        return page
    }

    /**
     * A course page's classes in one line under its name: the hours a week by kind and how many classes
     * ("Lecture 2 h · Tutorial 1 h · 3 classes a week"). A tap opens the course's class sheet, with each
     * class's day, time and room. Null for a course with no classes in the timetable.
     */
    private fun hoursLine(h: SpectrumHost, code: String): View? {
        val ui = h.ui
        val course = h.timetable.courses.firstOrNull { code.isNotEmpty() && it.code == code } ?: return null
        val sessions = h.timetable.sessions.filter { it.course == course }
        if (sessions.isEmpty()) return null
        val line = "${hoursByType(sessions)} · ${sessions.size} ${if (sessions.size == 1) "class" else "classes"} a week${if (sessions.any { it.room == "Online" }) " · online" else ""}"
        return ui.text(line, 13.5f, ui.p.muted).apply {
            contentDescription = "$line. Opens the class times."
            setOnClickListener { h.openSheet(course, null) }
        }
    }

    /** A section's name as a heading: bold, smaller set in; greyed, with a lock when it isn't open to this student. */
    private fun sectionName(ui: Ui, node: CourseOutline.Node, depth: Int) = ui.row(gap = 8f).apply {
        val closed = node.restricted || node.hidden
        addView(ui.text(node.name, if (depth == 0) 18f else 16f, if (closed) ui.p.muted else ui.p.text, ui.f.bodyBold), ui.grow())
        if (node.restricted) addView(ui.icon(R.drawable.ic_lock, ui.p.muted, 16f).apply { contentDescription = "Not available to you" })
    }

    /**
     * What a section holds, as on Spectrum's page: what it waits for (another group's), its summary, its
     * activities and texts with its subsections where they sit, then the sections in it. A hidden one shows
     * only "Not available". Every text in full and at reading size: nothing behind Show more. A long press
     * selects it to copy.
     */
    private fun sectionBody(h: SpectrumHost, node: CourseOutline.Node, folder: String, depth: Int, key: String): LinearLayout {
        val ui = h.ui
        val p = ui.p
        val body = ui.column()
        if (node.hidden) {
            body.addView(ui.text("Not available", 14f, p.muted), ui.wide(bottom = 6f))
            return body
        }
        val availability = node.section.optString("availability")
        if (hasContent(availability)) body.addView(RichText.view(h, availability, "$key-a", folder, 2, 13.5f, p.muted, h.expanded, selectable = true), ui.wide(bottom = 8f))
        val summary = node.section.optString("summary")
        if (hasContent(summary)) body.addView(withNew(ui, node.section.optBoolean("fresh") && !node.restricted, textBlock(ui, RichText.view(h, summary, "$key-s", folder, 0, 16f, expanded = h.expanded, selectable = true))), ui.wide(bottom = 8f))
        val list = ui.column(gap = 8f)
        node.items.forEachIndexed { mi, item ->
            val sub = item.sub
            if (sub != null) list.addView(nested(h, sub, folder, depth + 1, "$key-$mi"))
            else moduleView(h, item.module, folder, "$key-$mi")?.let(list::addView)
        }
        for ((ci, child) in node.children.withIndex()) {
            list.addView(if (child.link) sectionCard(h, child, folder) else nested(h, child, folder, depth + 1, "$key-c$ci"))
        }
        if (list.childCount > 0) body.addView(list)
        return body
    }

    /** A section inside a section (a subsection, or one of Flexible sections' inner ones): set in, with a line down its side. */
    private fun nested(h: SpectrumHost, node: CourseOutline.Node, folder: String, depth: Int, key: String): View {
        val ui = h.ui
        return ui.row(gap = 12f).apply {
            setPadding(0, ui.dp(6), 0, ui.dp(2))
            addView(View(ui.context).apply { background = ui.shape(ui.p.line, 2f) }, LinearLayout.LayoutParams(ui.dp(3), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(ui.column().apply {
                addView(sectionName(ui, node, depth), ui.wide(bottom = 6f))
                addView(sectionBody(h, node, folder, depth, key))
            }, ui.grow())
        }
    }

    /**
     * A section Spectrum shows as a link to a page of its own (or as a card, when a course shows one
     * section per page): its name, how much is in it and its summary, as Spectrum shows them (a lecturer's
     * card under their name), and a tap opens its page. One that isn't open to this student is greyed and
     * says why, and doesn't open.
     */
    private fun sectionCard(h: SpectrumHost, node: CourseOutline.Node, folder: String, mark: View? = null): LinearLayout {
        val ui = h.ui
        val p = ui.p
        val closed = node.restricted || node.hidden
        val card = ui.column().apply {
            background = if (closed) ui.shape(Color.TRANSPARENT, 12f, p.line) else ui.pressable(ui.shape(p.surface, 12f, p.line), 12f)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(12), ui.dp(12))
        }
        val inside = listOfNotNull(
            node.activities.takeIf { it > 0 }?.let { "$it ${if (it == 1) "activity" else "activities"}" },
            node.children.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "section" else "sections"}" },
        ).joinToString(" · ").ifEmpty { if (node.hidden) "Not available" else "" }
        card.addView(ui.row(gap = 10f).apply {
            minimumHeight = ui.dp(24)
            addView(ui.column().apply {
                addView(ui.text(node.name, 16.5f, if (closed) p.muted else p.text, ui.f.bodyBold))
                if (inside.isNotEmpty()) addView(ui.text(inside, 11f, p.muted, ui.f.mono), ui.wide(top = 3f))
            }, ui.grow())
            mark?.let(::addView)
            if (node.restricted) addView(ui.icon(R.drawable.ic_lock, p.muted, 16f).apply { contentDescription = "Not available to you" })
            if (!closed) addView(ui.icon(R.drawable.ic_chevron, p.faint), LinearLayout.LayoutParams(ui.dp(8), ui.dp(16)))
        })
        val availability = node.section.optString("availability")
        if (node.restricted && hasContent(availability)) card.addView(RichText.view(h, availability, "c${node.id}-a", folder, 2, 13.5f, p.muted, h.expanded), ui.wide(top = 6f))
        val summary = node.section.optString("summary")
        if (!node.hidden && hasContent(summary)) card.addView(RichText.view(h, summary, "c${node.id}-s", folder, 0, 15f, p.text, h.expanded, selectable = true), ui.wide(top = 8f))
        if (!closed) card.setOnClickListener { h.showSection(node.id) }
        // Something new inside: the New button opens it ([jumpToNew]).
        if (!closed && freshIn(node) > 0) card.tag = node
        card.contentDescription = listOf(node.name, inside, if (closed) "not available" else "opens its page").filter { it.isNotEmpty() }.joinToString(", ")
        return card
    }

    /**
     * One activity or text on a course page: a text block (a lone dividing line as a line), a file, a folder
     * opening in place, a link or any other activity opening in the app's Spectrum view, with its dates, its
     * description and what it waits for under it. One that isn't open to this student (another group's) is
     * greyed with a lock and doesn't open, as on Spectrum's page. Null for an empty text.
     */
    private fun moduleView(h: SpectrumHost, m: JSONObject, folder: String, key: String): View? {
        val ui = h.ui
        val p = ui.p
        val kind = m.optString("kind")
        val restricted = m.optBoolean("restricted")
        val availability = m.optString("availability")
        if (kind == "label") {
            val html = m.optString("html")
            return when {
                restricted -> if (hasContent(availability)) RichText.view(h, availability, "$key-a", folder, 2, 13.5f, p.muted, h.expanded, selectable = true) else null
                SpectrumHtml.isRule(html) -> rule(ui)
                hasContent(html) -> withNew(ui, m.optBoolean("fresh"), textBlock(ui, RichText.view(h, html, key, folder, 0, 16f, expanded = h.expanded, selectable = true)))
                else -> null
            }
        }
        val item = ui.column()
        val files = m.optJSONArray("files")?.objects().orEmpty()
        if (m.optBoolean("fresh") && !restricted) {
            item.tag = FRESH
            item.addView(newChip(ui), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(4) })
        }
        when {
            restricted -> item.addView(ui.row(gap = 10f).apply {
                background = ui.shape(Color.TRANSPARENT, 12f, p.line)
                minimumHeight = ui.dp(48)
                setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11))
                addView(ui.icon(R.drawable.ic_lock, p.faint, 18f))
                addView(ui.text(m.optString("name"), 15.5f, p.muted, ui.f.bodySemi), ui.grow())
                m.optString("label").takeIf { it.isNotEmpty() }?.let { addView(ui.text(it, 11f, p.faint, ui.f.mono)) }
                contentDescription = "${m.optString("name")}, not available to you"
            })
            kind == "file" && files.size == 1 -> item.addView(fileButton(h, files[0], folder, label = m.optString("name")))
            kind == "folder" || kind == "file" -> {
                // Opens in place; rebuilding the page would lose the scroll position.
                val sub = ui.column(gap = 6f).apply { setPadding(ui.dp(14), ui.dp(6), 0, ui.dp(2)) }
                for (f in files) sub.addView(fileButton(h, f, folder))
                val chevron = Motion.chevron(ui, "$key-files" in h.expanded)
                sub.visibility = if ("$key-files" in h.expanded) View.VISIBLE else View.GONE
                lateinit var button: LinearLayout
                button = moduleButton(ui, R.drawable.ic_tab_courses, m.optString("name"), "${files.size} files") {
                    Motion.resize(button)
                    flip(h, "$key-files", sub, chevron)
                }
                button.addView(chevron, LinearLayout.LayoutParams(ui.dp(8), ui.dp(16)))
                item.addView(button)
                item.addView(sub)
            }
            else -> item.addView(moduleButton(ui, if (kind == "url") R.drawable.ic_link else R.drawable.ic_module, m.optString("name"), m.optString("label")) { h.openUrl(m.optString("url")) })
        }
        val dates = m.optJSONArray("dates")?.objects().orEmpty().filter { it.optLong("time") > 0 }
            .joinToString(" · ") { "${it.optString("label")} ${dayLabel(it.getLong("time"))} ${hm(it.getLong("time"))}" }
        if (!restricted && dates.isNotEmpty()) item.addView(ui.text(dates, 13.5f, p.muted).apply { setPadding(ui.dp(42), ui.dp(4), ui.dp(4), 0); RichText.selectable(this) })
        val html = m.optString("html")
        if (!restricted && hasContent(html)) item.addView(RichText.view(h, html, "$key-d", folder, 0, 15f, p.text, h.expanded, selectable = true).apply { setPadding(ui.dp(42), ui.dp(6), ui.dp(4), ui.dp(2)) })
        // A long list of conditions folds under Show more, as on Spectrum's page.
        if (hasContent(availability)) item.addView(RichText.view(h, availability, "$key-a", folder, 2, 13.5f, p.muted, h.expanded, selectable = true).apply { setPadding(ui.dp(42), ui.dp(4), ui.dp(4), ui.dp(2)) })
        return item
    }

    // --- What's new on a course page: the button by the course code ----------------------------

    /** The tag on an activity marked New ([CourseUpdates]); a section's card with something new inside has its node as tag. */
    private val FRESH = Any()

    /** The New button opened a section's page: the page goes on to its first new thing once it's shown. */
    private var jumpOnOpen = false

    /** [text] (a section's or a text block's) under a New chip when it's [fresh], tagged for the New button; else [text] itself. */
    private fun withNew(ui: Ui, fresh: Boolean, text: View): View = if (!fresh) text else ui.column().apply {
        tag = FRESH
        addView(newChip(ui), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(4) })
        addView(text)
    }

    /** How many things marked New are in [node] (its text, its activities), its subsections and its sections (another group's don't count). */
    private fun freshIn(node: CourseOutline.Node): Int =
        (if (node.section.optBoolean("fresh") && !node.restricted && !node.hidden && hasContent(node.section.optString("summary"))) 1 else 0) +
        node.items.sumOf { i -> i.sub?.let(::freshIn) ?: if (i.module.optBoolean("fresh") && !i.module.optBoolean("restricted")) 1 else 0 } + node.children.sumOf(::freshIn)

    /** What's new under [v], in the page's order: activities marked New, and cards of sections with something new. */
    private fun freshViews(v: View, into: MutableList<View>): List<View> {
        if (v.tag === FRESH || v.tag is CourseOutline.Node) into += v
        else if (v is ViewGroup) for (i in 0 until v.childCount) freshViews(v.getChildAt(i), into)
        return into
    }

    /**
     * "2 new ↓" in the accent, on the course code's line. Each tap goes to the next new thing on the page
     * ([onPage] gives what holds them), then back to the first; it opens a folded section on the way, and a
     * section shown as a page of its own.
     */
    private fun newButton(h: SpectrumHost, count: Int, onPage: () -> View): View {
        val ui = h.ui
        val p = ui.p
        var next = 0
        return FrameLayout(ui.context).apply {
            contentDescription = "$count new on this page. Goes to ${if (count == 1) "it" else "each in turn"}."
            minimumHeight = ui.dp(48)
            addView(ui.row(gap = 6f).apply {
                background = ui.pressable(ui.shape(p.accent, 99f), 99f)
                setPadding(ui.dp(14), ui.dp(8), ui.dp(12), ui.dp(8))
                addView(ui.text("$count new", 14f, p.accentInk, ui.f.bodyBold))
                addView(ui.icon(R.drawable.ic_arrow, p.accentInk, 16f).apply { rotation = 90f })
                isDuplicateParentStateEnabled = true
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            setOnClickListener {
                Haptics.tick(this)
                val holder = onPage()
                @Suppress("UNCHECKED_CAST")
                next = jumpToNew(h, holder, next, holder.tag as? Map<View, () -> Unit> ?: emptyMap())
            }
        }
    }

    /**
     * Goes to the new thing at [index] under [holder] (from the first past the last): opens its section if
     * it's folded ([unfold]: a folded body to what opens it), glides it to the top and pops its New; a
     * section's card opens that section's page, which goes on to its own first. The index of the next one.
     */
    private fun jumpToNew(h: SpectrumHost, holder: View, index: Int, unfold: Map<View, () -> Unit>): Int {
        val all = freshViews(holder, ArrayList())
        if (all.isEmpty()) return 0
        val at = index % all.size
        val target = all[at]
        (target.tag as? CourseOutline.Node)?.let { node ->
            jumpOnOpen = true
            h.showSection(node.id)
            return at + 1
        }
        var v: View? = target
        while (v != null && v !== holder) {
            if (v.visibility != View.VISIBLE) unfold[v]?.invoke()
            v = v.parent as? View
        }
        // Once it's laid out open: there, then its New pops as it arrives.
        target.post {
            h.scrollTo(target)
            (target as? ViewGroup)?.getChildAt(0)?.let { chip -> chip.postDelayed({ Motion.pop(chip, 0.5f) }, 280) }
        }
        return at + 1
    }

    /** One thing a long press offers ([popMenu]): an icon in the accent, what it does, and doing it. */
    class Choice(val icon: Int, val label: String, val action: () -> Unit)

    /** [pinMenu]'s choice: a pin and "Pin to top", or an outline pin and "Unpin". */
    fun pinChoice(pinned: Boolean, toggle: () -> Unit = {}) =
        Choice(if (pinned) R.drawable.ic_pin else R.drawable.ic_pin_on, if (pinned) "Unpin" else "Pin to top", toggle)

    /** A long press's card ([popMenu]): its [choices] as rows, a line between them; [pick] gets the one tapped. */
    fun menuCard(ui: Ui, choices: List<Choice>, pick: (Choice) -> Unit = {}) = ui.column().apply {
        background = ui.shape(ui.p.surface, 14f, ui.p.line)
        clipToOutline = true // the rows' ripples keep to the rounded corners
        elevation = ui.dp(10f).toFloat()
        for ((n, choice) in choices.withIndex()) {
            if (n > 0) addView(rule(ui))
            addView(ui.row(gap = 10f).apply {
                minimumHeight = ui.dp(48)
                background = ui.pressable(ui.shape(Color.TRANSPARENT, 0f), 0f)
                setPadding(ui.dp(14), ui.dp(12), ui.dp(18), ui.dp(12))
                addView(ui.icon(choice.icon, ui.p.accentText, 18f))
                addView(ui.text(choice.label, 15f, ui.p.text, ui.f.bodySemi))
                setOnClickListener { pick(choice) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /**
     * What a long press on a section's name offers: "Pin to top", or "Unpin" for a pinned one ([popMenu]).
     */
    private fun pinMenu(ui: Ui, heading: View, pinned: Boolean, toggle: () -> Unit) = popMenu(ui, heading, listOf(pinChoice(pinned, toggle)))

    /**
     * [card] (a [menuCard]) with room around it for its shadow, which the popup's window would otherwise cut. The
     * room is padding, and padding clips what's in it unless told not to: the shadow was cut to the card's own
     * square, grey corners round a rounded card.
     */
    fun menuRoom(ui: Ui, card: View) = FrameLayout(ui.context).apply {
        setPadding(ui.dp(MENU_SIDE), ui.dp(MENU_TOP), ui.dp(MENU_SIDE), ui.dp(MENU_FOOT))
        clipChildren = false
        clipToPadding = false
        // As wide as its widest row: measured with room to spare, the lines between the rows take all of it.
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        addView(card, FrameLayout.LayoutParams(card.measuredWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The room [menuRoom] leaves (dp): the shadow falls below the card. */
    const val MENU_SIDE = 20f
    const val MENU_TOP = 12f
    const val MENU_FOOT = 28f

    /**
     * A [menuCard] of [choices] on a small popup that grows out of [heading], what was long pressed, with a vibration
     * as it comes up: under it, or over it where there's no room under it. A tap on one does it; a tap anywhere else
     * puts the card away.
     */
    private fun popMenu(ui: Ui, heading: View, choices: List<Choice>) {
        lateinit var popup: android.widget.PopupWindow
        val card = menuCard(ui, choices) { choice ->
            Haptics.tick(heading)
            popup.dismiss()
            choice.action()
        }
        val room = menuRoom(ui, card)
        popup = android.widget.PopupWindow(room, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = 0f
            animationStyle = 0
            isClippingEnabled = false // placed below, with its room past the screen's edge if need be
        }
        room.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val at = IntArray(2).also(heading::getLocationInWindow)
        val tall = card.measuredHeight
        val screen = heading.rootView.height - ui.dp(32)
        val over = at[1] + heading.height + tall > screen
        val top = (if (over) at[1] - tall else at[1] + heading.height - ui.dp(2)).coerceIn(ui.dp(32), maxOf(ui.dp(32), screen - tall))
        Haptics.threshold(heading, true)
        popup.showAtLocation(heading, Gravity.NO_GRAVITY, at[0] - ui.dp(MENU_SIDE), top - ui.dp(MENU_TOP))
        if (!Motion.enabled) return
        card.pivotX = 0f
        card.pivotY = if (over) tall.toFloat() else 0f
        card.scaleX = 0.8f
        card.scaleY = 0.8f
        card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).spring(Motion.BOUNCY).start()
        Motion.fade(card, 0f, 1f, 120)
    }

    private fun hasContent(html: String) = html.contains("<img", ignoreCase = true) ||
        android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT).toString().replace(Regex("[\\s\\u200b\\u00a0\\uFFFC]"), "").isNotEmpty()

    private fun textBlock(ui: Ui, content: View) = FrameLayout(ui.context).apply {
        background = ui.shape(ui.p.surface, 12f, ui.p.line)
        setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        addView(content)
    }

    private fun moduleButton(ui: Ui, icon: Int, name: String, meta: String, onClick: () -> Unit) = ui.row(gap = 10f).apply {
        background = ui.pressable(ui.shape(ui.p.surface, 12f, ui.p.line), 12f)
        minimumHeight = ui.dp(48)
        setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11))
        addView(ui.icon(icon, ui.p.muted, 18f))
        addView(ui.text(name, 15.5f, ui.p.text, ui.f.bodySemi), ui.grow())
        if (meta.isNotEmpty()) addView(ui.text(meta, 11f, ui.p.muted, ui.f.mono))
        setOnClickListener { onClick() }
    }

    private fun fileButton(h: Host, f: JSONObject, code: String, label: String? = null): View {
        val ui = h.ui
        val name = f.optString("name")
        val size = f.optLong("size")
        val meta = listOf(name.substringAfterLast('.', "").uppercase().take(4), if (size <= 0) "" else if (size < 1_000_000) "${maxOf(1, size / 1000)} KB" else "${"%.1f".format(size / 1e6)} MB")
            .filter { it.isNotEmpty() }.joinToString(" · ")
        return ui.row(gap = 10f).apply {
            background = ui.pressable(ui.shape(ui.p.surface, 12f, ui.p.line), 12f)
            minimumHeight = ui.dp(48)
            setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11))
            addView(ui.icon(R.drawable.ic_file, ui.p.muted, 18f))
            addView(ui.text(label ?: name, 15.5f, ui.p.text, ui.f.bodySemi), ui.grow())
            if (meta.isNotEmpty()) addView(ui.text(meta, 11f, ui.p.muted, ui.f.mono))
            setOnClickListener { h.openFile(f, code.ifEmpty { "Spectrum" }) }
        }
    }
}
