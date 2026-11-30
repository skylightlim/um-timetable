package com.skylightlim.umtimetable

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import java.io.File

/**
 * Debug only: draws one page of the app into a PNG without showing anything on screen, so pages can
 * be checked while the phone is in use. The page content only (no top bar or tabs), at the phone's
 * full width, from cached data.
 *
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugRenderReceiver \
 *     --es view files [--ei course 151 [--ei section 491688]] [--ei day 1] [--ez dark true] [--ei width 1280] [--ei dow 2 --ei min 700]
 *   adb shell run-as com.skylightlim.umtimetable cat cache/render/files.png > files.png
 *
 * view: day, week, due, files (the Courses tab, with each course's news and grades: --ez open true opens
 * every fold), settings; course opens one course page from its cache, and section (a Spectrum section
 * id) that section's own page, as a card or a linked section opens.
 * view icon draws the launcher icon with the phone's mask (icon.png) and its themed layer (icon-mono.png).
 * dow (0 Sunday … 6 Saturday) and min (minutes after midnight) pretend it's another time of the week.
 * --ez fresh true with a course marks three of its activities New for this render (the New button by the code).
 * view files with --ez sample true draws made-up marks for the first three courses instead of the synced
 * ones (to check the mark cards while Spectrum has none); --ez open true shows them.
 * --ei hold N (with any page): on a hidden display of the app's own, the page's Nth thing that takes a long press
 * (0 first; selectable text aside) held, and what comes up drawn over it as the phone draws it, shadows and all
 * (held-<view>.png). The only drawing with shadows: the rest are drawn without the phone's graphics.
 * view due with --ez sample true draws made-up deadlines (late, minutes, hours, days) and attendance
 * (open, about to open, not in Spectrum's calendar).
 * --ef fontScale 1.3 draws at a larger system font size (this render only).
 * --ei weekShift N draws day and week N weeks on from the strip's own week (as swiping on Week does).
 * --es scheme gold|blue|red|pastel draws in that accent scheme instead of the chosen one.
 * --ez open true draws every fold and "Show more" opened.
 * view webbar draws the web screens' top bar (--es bar spectrum|maya|timeedit|login).
 * view week or day with --ez sample true draws made-up plans on it (--ei boxDay 2 --ei boxAt 900: with the selection box
 * waiting on Tuesday 15:00); view plan draws the plan editor's card
 * (--ez new false: a saved plan's, with Delete; --ei ahead 3: dated 3 days from today, so its reminders show;
 * --ei maxEnd 1140: room until 19:00, so How long's wheel runs on; --ei cap 260: its middle at most 260dp, scrolling, as
 * when the keyboard leaves too little room).
 * view scene draws the sign-in poster's fight as a contact sheet, a frame every --ei step ms (200); with --ei fps 30
 * instead, each frame on its own (cache/render/scene/0000.png …, 960 × 540) for a video, a second en garde after.
 * view occcard draws Settings' card for choosing an occurrence (--es code CODE); view shortcard its card for a short name.
 * view examscard draws Settings' Exams card, listing the saved exams still to come.
 * view log draws the attendance log's page from the phone's log: its Classes tab (--ez all true: All).
 * view classcard draws the card a long press on a class on Week brings up (--ei session N: the timetable's Nth
 * class, else the first).
 * view pinmenu draws the card a long press on a course page's section name brings up (--ez pinned true: Unpin).
 * view signout draws the Sign out question's card. view settings draws the Settings tab's page (--ez signedIn true|false
 * for either Account row); view signin the first-run sign-in poster, at screen height (or --ei height px).
 * view sheet draws a class sheet: --es code WIX1002 for the course's sheet, plus --ei session N for its
 * Nth class of the week (0 first); --ez edit true draws it in its edit mode (after a tap on its pen).
 * view scan draws the attendance QR scanner at screen height over a stand-in for the camera (a made-up code in
 * the frame): --es state aim|working|done|trouble|camera (the camera refused), --es what "WIX1001 tutorial" as
 * from auto attendance's notification (the reason line and Open in Spectrum); --es others 'NAME|NAME' with other
 * accounts, and then also --es state half (the user marked, the code changed before the others) or out (the first
 * other account has to sign in again); --ef pulse MS: the frame MS into its pulse while aiming (0–510 moves).
 * view webbar --es bar account: an other account's sign-in.
 */
class DebugRenderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // --es shortName WIA1000=FOP: draws with that short name, then puts back what was there.
        intent.getStringExtra("shortName")?.split("=", limit = 2)?.takeIf { it.size == 2 }?.let { (code, form) ->
            val before = ShortForms.all(context).optString(code)
            ShortForms.set(context, code, form)
            android.os.Handler(android.os.Looper.getMainLooper()).post { ShortForms.set(context, code, before) }
        }
        // --es classEdits '{"courses":{…},"classes":{…}}': draws with those class sheet changes, then puts back what was there.
        intent.getStringExtra("classEdits")?.let { json ->
            val prefs = uiPrefs(context)
            val before = prefs.getString("classEdits", null)
            prefs.edit().putString("classEdits", json).commit()
            Timetable.forget()
            android.os.Handler(android.os.Looper.getMainLooper()).post { prefs.edit().putString("classEdits", before ?: "{}").commit(); Timetable.forget() }
        }
        if (intent.hasExtra("bench")) return bench(context, intent.getIntExtra("bench", 20))
        if (intent.getStringExtra("view") == "widget") return widget(context, intent)
        if (intent.getStringExtra("view") == "icon") return icon(context)
        if (intent.getStringExtra("view") == "tabicons") return tabIcons(context)
        if (intent.getStringExtra("view") == "duel") return duel(context, intent.getBooleanExtra("dark", false))
        if (intent.getStringExtra("view") == "duelloop") return duelLoop(context)
        if (intent.getStringExtra("view") == "scene" && intent.hasExtra("fps")) return sceneFrames(context, intent.getIntExtra("fps", 30))
        if (intent.getStringExtra("view") == "scene") return scene(context, intent.getIntExtra("step", 200))
        val view = intent.getStringExtra("view") ?: "files"
        val dark = intent.getBooleanExtra("dark", false)
        val width = intent.getIntExtra("width", context.resources.displayMetrics.widthPixels)
        // --ef fontScale 1.3: as with Android's larger font sizes, without touching the phone's setting.
        val scaled = intent.getFloatExtra("fontScale", 0f).takeIf { it > 0f }?.let { k ->
            context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration).apply { fontScale = k })
        } ?: context
        val c = ContextThemeWrapper(scaled, R.style.Theme_UMTimetable)
        val now = if (intent.hasExtra("dow")) Now(intent.getIntExtra("dow", 2), intent.getIntExtra("min", 700).toFloat()) else Now.current()
        val forced = intent.getStringExtra("scheme")?.let { name -> Scheme.entries.firstOrNull { it.name.equals(name, true) } }
        val scheme = forced ?: Scheme.load(context)
        val host = Host(c, Ui(c, scheme.applyTo(if (dark) Palette.DARK else Palette.LIGHT), Fonts(c)), now, forced).apply {
            openCourse = intent.getIntExtra("course", 0).takeIf { it > 0 }
            openSection = intent.getIntExtra("section", 0).takeIf { it > 0 }
            weekShift = intent.getIntExtra("weekShift", 0)
            if (intent.getBooleanExtra("open", false)) expanded = object : HashSet<String>() { override fun contains(element: String) = true }
        }
        // --ez fresh true with --ei course N: three of the course page's activities (first, middle, last) and the first
        // section with a text marked New for this render, the user's own marks put back after it.
        val marksBefore = SpectrumStore.read(context, "course-marks")
        host.openCourse?.takeIf { intent.getBooleanExtra("fresh", false) }?.let { id ->
            val sections = host.courseContents(id)?.optJSONArray("sections")?.objects().orEmpty()
            val modules = sections.flatMap { it.optJSONArray("modules")?.objects().orEmpty() }
                .filter { it.optBoolean("uservisible", true) && it.optString("kind") != "subsection" && it.optString("kind") != "label" }
            val keys = modules.takeIf { it.isNotEmpty() }?.let { listOf(0, it.size / 2, it.size - 1).distinct().map { i -> "${it[i].optInt("cmid")}" } }.orEmpty() +
                listOfNotNull(sections.firstOrNull { it.optBoolean("uservisible", true) && SpectrumSync.plain(it.optString("summary")).isNotBlank() }?.let { "s${it.optInt("id")}" })
            if (keys.isNotEmpty()) CourseUpdates.markNew(context, id, keys)
        }
        val page = when (view) {
            "week" -> WeekScreen.build(host, if (intent.getBooleanExtra("sample", false)) samplePlans(host) else null)
            // The plan editor's card: --ez new false for a saved plan's (with Delete), --ei ahead, --ei maxEnd
            "plan" -> PlanSheet.build(host.ui, samplePlans(host)[1].let {
                val dated = if (intent.hasExtra("ahead")) it.copy(date = java.time.LocalDate.now().plusDays(intent.getIntExtra("ahead", 0).toLong())) else it
                if (intent.getBooleanExtra("new", true)) dated.copy(text = "") else dated
            }, intent.getBooleanExtra("new", true), intent.getIntExtra("maxEnd", 16 * 60 + 30)).also { e ->
                // --ei cap N: the card's middle at most N dp, as when the keyboard leaves too little room.
                intent.getIntExtra("cap", 0).takeIf { it > 0 }?.let { e.scroll.cap = host.ui.dp(it) }
            }.card
            // The card for choosing an occurrence (--es code CODE, else the timetable's first course), with made-up options 1–20.
            "occcard" -> FrameLayout(c).apply {
                setPadding(host.ui.dp(4), host.ui.dp(16), host.ui.dp(4), host.ui.dp(24))
                val course = host.timetable.courses.firstOrNull { it.code == intent.getStringExtra("code") } ?: host.timetable.courses.first()
                addView(SettingsSheet.occurrenceCard(host.ui, course.code, course.short, course.color, (1..20).toList(), course.occ, course.occ) {})
            }
            "shortcard" -> FrameLayout(c).apply {
                setPadding(host.ui.dp(4), host.ui.dp(16), host.ui.dp(4), host.ui.dp(24))
                val course = host.timetable.courses.firstOrNull { it.code == intent.getStringExtra("code") } ?: host.timetable.courses.first()
                addView(SettingsSheet.shortFormCard(host.ui, course) {})
            }
            // A class's card off Week (--ei session N).
            "classcard" -> FrameLayout(c).apply {
                setPadding(host.ui.dp(4), host.ui.dp(16), host.ui.dp(4), host.ui.dp(24))
                val s = host.timetable.sessions.getOrNull(intent.getIntExtra("session", 0)) ?: host.timetable.sessions.first()
                addView(ClassCard.build(host.ui, s).card)
            }
            // Settings' Exams card, with the saved exams still to come.
            "examscard" -> FrameLayout(c).apply {
                setPadding(host.ui.dp(4), host.ui.dp(16), host.ui.dp(4), host.ui.dp(24))
                addView(SettingsSheet.examsCard(host.ui, Exams.ahead(context), host.timetable) {})
            }
            // The card a long press on a course page's section name brings up (--ez pinned true: "Unpin").
            "pinmenu" -> FrameLayout(c).apply {
                setPadding(host.ui.dp(16), host.ui.dp(16), host.ui.dp(16), host.ui.dp(24))
                addView(SpectrumScreens.menuCard(host.ui, listOf(SpectrumScreens.pinChoice(intent.getBooleanExtra("pinned", false)))), FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            "due" -> if (intent.getBooleanExtra("sample", false)) sampleDue(context, host) else SpectrumScreens.due(host)
            "files" -> if (intent.getBooleanExtra("sample", false)) SpectrumScreens.courses(host, sampleGrades(context)) else SpectrumScreens.courses(host)
            // --ez open true: the Occurrences fold open.
            "settings" -> SettingsSheet.also { it.occurrencesOpen = intent.getBooleanExtra("open", false) }.build(host, c, intent.getBooleanExtra("signedIn", SpectrumStore.signedIn(context)))
            "signin" -> SignInScreen.build(host.ui) {}
            "scan" -> scan(c, intent)
            // The attendance log's page: Classes, or All with --ez all true.
            "log" -> AttendanceLogPage.build(host, intent.getBooleanExtra("all", false))
            // The top bar as MainActivity lays it out: --es view title --es page Courses|Due|day|week (day and week
            // with their widest titles)
            "title" -> host.ui.row().apply {
                setPadding(host.ui.dp(0), host.ui.dp(6), 0, host.ui.dp(10))
                val page = intent.getStringExtra("page") ?: "Courses"
                addView(when (page) {
                    "day" -> dayTitle(host.ui, "Wednesday", "30 Sep", true, dayGlance(Timetable.load(context).day(2)))
                    "week" -> weekTitle(host.ui, "28 Sep – 2 Oct", "W5", "of 14", "3 deadlines this week")
                    else -> pageTitle(host.ui, page, SpectrumScreens.summary(host, mapOf("Courses" to "files").getOrElse(page) { page.lowercase() }))
                }, host.ui.grow())
            }
            // The web screens' top bar: --es bar spectrum|maya|timeedit|login
            "webbar" -> when (intent.getStringExtra("bar") ?: "maya") {
                "spectrum" -> WebBar(host.ui, "Spectrum", "Assignment 2: Group report (Week 6)", "Done", null, null, compact = true) {}
                "login" -> WebBar(host.ui, "SiswaMail", "Sign in to Spectrum", "Cancel", "Sign in with your SiswaMail. Your login stays on this phone; the app only talks to Spectrum.", null, compact = false) {}
                "account" -> WebBar(host.ui, "Another account", "Sign in", "Cancel", "Sign in with the other SiswaMail. It's only marked when you scan a QR code: the app doesn't sync or read its Spectrum. At \"Stay signed in?\" choose Yes.", null, compact = false) {}
                "timeedit" -> WebBar(host.ui, "TimeEdit", "Get your timetable", "Close", "Reading your 5 courses on TimeEdit…", "Get timetable", compact = false) {}.also { it.action.isEnabled = false }
                else -> WebBar(host.ui, "MAYA", "Import your timetable", "Close", "Sign in to MAYA, and the app opens your timetable and reads it. Your password goes only to MAYA or Microsoft; this app never sees it.", "Read this page", compact = false) {}
            }.view.apply { setBackgroundColor(host.ui.p.ground) }
            "signout" -> ConfirmDialog.card(host.ui, MainActivity.SIGN_OUT_TITLE, MainActivity.SIGN_OUT_BODY, "Sign out", {}, {}, hold = true)
            "sheet" -> {
                val tt = Timetable.load(context)
                val course = tt.courses.first { it.code == intent.getStringExtra("code") }
                val session = intent.getIntExtra("session", -1).takeIf { it >= 0 }
                    ?.let { i -> tt.sessions.filter { it.course == course }.sortedWith(compareBy({ it.day }, { it.start }))[i] }
                ClassSheet.build(host, c, course, session, editing = intent.getBooleanExtra("edit", false)) {}
            }
            // --ez newSemester true|false: with (or without) the card for a timetable that's last semester's.
            else -> DayScreen.build(host, intent.getIntExtra("day", homeDay(Timetable.load(context), now)), if (intent.getBooleanExtra("sample", false)) samplePlans(host) else null,
                if (intent.hasExtra("newSemester")) intent.getBooleanExtra("newSemester", false) else null)
        }
        if (intent.getBooleanExtra("fresh", false)) SpectrumStore.write(context, "course-marks", marksBefore ?: "{}")
        // --ez tapMore true: taps the first "Show more" before drawing, to check the toggle itself.
        if (intent.getBooleanExtra("tapMore", false)) {
            fun find(v: View): View? = if (v is android.widget.TextView && v.text.toString() == "Show more") v
                else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
            Log.i("UMTimetable", "debug render: tapMore ${find(page)?.performClick()}")
        }
        val frame = FrameLayout(c).apply {
            setBackgroundColor(host.ui.p.ground)
            // A sheet runs edge to edge, from the bottom of the screen.
            if (view != "sheet" && view != "signin" && view != "webbar" && view != "scan") setPadding(host.ui.dp(16), 0, host.ui.dp(16), host.ui.dp(24))
            // As the app's page holder: what reaches into the margins (Week's grid) isn't cut off there.
            clipToPadding = false
            addView(page)
        }
        frame.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            if (view == "signin" || view == "scan") View.MeasureSpec.makeMeasureSpec(intent.getIntExtra("height", context.resources.displayMetrics.heightPixels), View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
        // --ez bounds true: every view's place and size (and a text's baseline) in logcat, as "bounds".
        if (intent.getBooleanExtra("bounds", false)) logBounds(frame, 0)
        if (intent.hasExtra("hold")) return held(context, frame, view, dark, intent.getIntExtra("hold", 0))
        // Week with --ez sample true --ei boxDay D --ei boxAt MIN: the selection box waiting there (taken or free).
        if (intent.hasExtra("boxDay")) {
            fun grid(v: View): WeekGrid? = v as? WeekGrid ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { grid(g.getChildAt(it)) } }
            grid(frame)?.previewBox(samplePlans(host)[1], intent.getIntExtra("boxDay", 2), intent.getIntExtra("boxAt", 15 * 60))
        }
        // Settings with --ef hopAt 0.36: the chosen theme's dot posed that far into its hop.
        if (intent.hasExtra("hopAt")) {
            fun find(v: View): android.view.ViewGroup? =
                if (v is android.view.ViewGroup && v.contentDescription?.endsWith("theme, chosen") == true) v
                else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
            find(frame)?.getChildAt(0)?.let { Motion.hopAnimator(it, host.ui.dp(9f).toFloat()).setCurrentFraction(intent.getFloatExtra("hopAt", 0.36f)) }
        }
        val bitmap = Bitmap.createBitmap(frame.measuredWidth, frame.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        frame.draw(Canvas(bitmap))
        save(context, bitmap, "$view${host.openCourse?.let { "-$it" } ?: ""}${if (dark) "-dark" else ""}")
    }

    /**
     * The QR scanner's face (ScanScreen) in --es state, over a dim grey "camera" with a made-up attendance code where
     * the frame is, laid out as on screen (the status and navigation bars' room taken from the phone). The words are
     * the scanner's own for each state, with --es others' names for the other accounts.
     */
    private fun scan(c: Context, intent: Intent): View {
        val ui = Ui(c, Scheme.load(c).applyTo(Palette.DARK), Fonts(c))
        val what = intent.getStringExtra("what")
        val others = intent.getStringExtra("others")?.split('|')?.filter { it.isNotBlank() }.orEmpty()
        fun all(list: List<String>) = if (list.size < 2) list.joinToString() else list.dropLast(1).joinToString(", ") + " and " + list.last()
        val second = others.takeIf { it.isNotEmpty() }?.let(::all)
        val screen = ScanScreen(ui, what) {}
        val res = c.resources
        fun bar(name: String) = res.getIdentifier(name, "dimen", "android").takeIf { it != 0 }?.let(res::getDimensionPixelSize) ?: 0
        screen.inset(0, bar("status_bar_height"), 0, bar("navigation_bar_height"))
        val why = "The session needs its QR code scanned in class."
        when (intent.getStringExtra("state") ?: "aim") {
            "working" -> screen.show(ScanScreen.Mood.WORKING, "Marking ${if (others.size < 2) all(listOf("you") + others) else "you and ${others.size} others"}", "Sending the code to Spectrum…", null)
            "done" -> screen.show(ScanScreen.Mood.DONE, "Marked present",
                "WIX1001 · " + if (second != null) "Spectrum recorded ${all(listOf("you") + others)} at 10:02." else "Spectrum recorded it at 10:02.", "Done" to {})
            "half" -> screen.show(ScanScreen.Mood.AIM, "Marked you", "Not ${all(others.ifEmpty { listOf("your second account") })} yet: the code changed on the way. Keep it in the frame.", null, quiet = true)
            "out" -> screen.show(ScanScreen.Mood.AIM, "", "${others.firstOrNull() ?: "Your second account"} needs to sign in again before a scan marks them.", "Sign in again" to {}, quiet = true)
            "trouble" -> screen.show(ScanScreen.Mood.TROUBLE, "Only on UM's Wi-Fi", "Spectrum takes this session from the campus network only. Join UM's Wi-Fi, then scan again.", null, quiet = true)
            "camera" -> screen.show(ScanScreen.Mood.TROUBLE, "The camera is off", "Let ${c.getString(R.string.app_name)} use the camera to read the lecturer's QR code. It only reads codes: nothing is kept or sent but the code's link, to Spectrum.", "Allow the camera" to {})
            // Aiming: no card, but from auto attendance's notification, why and the class's page.
            else -> if (what != null) screen.show(ScanScreen.Mood.AIM, "", why, "Open in Spectrum" to {}, quiet = true) else screen.clear()
        }
        screen.settle(if (intent.hasExtra("pulse")) intent.getFloatExtra("pulse", 0f) else null)
        // The "camera": a lecture-hall grey, and a made-up code (sessid 1) a little smaller than the frame.
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode("https://spectrum.um.edu.my/mod/attendance/attendance.php?qrpass=Abc123&sessid=1",
            com.google.zxing.BarcodeFormat.QR_CODE, 0, 0, mapOf(com.google.zxing.EncodeHintType.MARGIN to 2))
        val code = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until height) for (x in 0 until width) setPixel(x, y, if (matrix[x, y]) 0xFF222222.toInt() else 0xFFE8E8E8.toInt())
        }
        val qr = android.widget.ImageView(c).apply {
            setImageBitmap(code)
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
            (drawable as? android.graphics.drawable.BitmapDrawable)?.paint?.isFilterBitmap = false
            rotation = -4f
        }
        val width = intent.getIntExtra("width", res.displayMetrics.widthPixels)
        val height = intent.getIntExtra("height", res.displayMetrics.heightPixels)
        val side = (minOf(width * 0.7f, height * 0.36f) * 0.78f).toInt()
        return FrameLayout(c).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF4A4F57.toInt(), 0xFF2E3238.toInt(), 0xFF1B1D21.toInt()))
            addView(qr, FrameLayout.LayoutParams(side, side).apply { leftMargin = (width - side) / 2; topMargin = (height * 0.42f - side / 2f).toInt() })
            addView(screen.view, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /**
     * The home-screen widget as the home screen would draw it (its RemoteViews applied here), at --ei w and --ei h
     * dp, else at each size the placed widgets are shown at (logged as "widget sizes"), else 4×4's 340×420:
     * widget-WxH.png, -dark with --ez dark true (the phone's dark mode; --es look light|dark|auto instead of the app's
     * choice, which may hold it to one). --ei dow/min pretend it's another time of the week; --es date YYYY-MM-DD
     * (with --ei min) another day, holidays and UM's weeks without classes included. --es kind exam draws the exam
     * countdown instead (exam-WxH.png); --es exams '<json array, as files/exams.json>' stands in for the saved exams;
     * --ei page N, --ez reapply true and --ez bounds true check its stack of pages (see below).
     */
    private fun widget(context: Context, intent: Intent) {
        val manager = android.appwidget.AppWidgetManager.getInstance(context)
        val exam = intent.getStringExtra("kind") == "exam"
        val provider = if (exam) ExamWidget::class.java else TimetableWidget::class.java
        val placed = manager.getAppWidgetIds(android.content.ComponentName(context, provider)).flatMap { id ->
            @Suppress("DEPRECATION")
            manager.getAppWidgetOptions(id).getParcelableArrayList<android.util.SizeF>(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty()
        }.distinct()
        Log.i("UMTimetable", "widget sizes: $placed")
        val sizes = if (intent.hasExtra("w")) listOf(android.util.SizeF(intent.getIntExtra("w", 340).toFloat(), intent.getIntExtra("h", 420).toFloat()))
            else placed.ifEmpty { listOf(if (exam) android.util.SizeF(190f, 200f) else android.util.SizeF(340f, 420f)) }
        // --es unit DAYS|MONTHS|YEARS|MINUTES|SECONDS: the exam countdown in that unit, as after taps on its time.
        val unit = intent.getStringExtra("unit")?.let { u -> CountUnit.entries.firstOrNull { it.name.equals(u, true) } } ?: CountUnit.DAYS
        val exams = intent.getStringExtra("exams")?.let { j -> org.json.JSONArray(j).let { a -> (0 until a.length()).map { Exam.from(a.getJSONObject(it)) } } } ?: Exams.all(context)
        val dark = intent.getBooleanExtra("dark", false)
        val ctx = context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (dark) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
        })
        // --es date YYYY-MM-DD draws it on that day (at --ei min, else 11:40), e.g. in a break week or on a holiday.
        val date = intent.getStringExtra("date")?.let { java.time.LocalDate.parse(it) } ?: java.time.LocalDate.now()
        val now = when {
            intent.hasExtra("dow") -> Now(intent.getIntExtra("dow", 2), intent.getIntExtra("min", 700).toFloat())
            intent.hasExtra("date") -> Now(date.dayOfWeek.value % 7, intent.getIntExtra("min", 700).toFloat())
            else -> Now.current()
        }
        val d = context.resources.displayMetrics.density
        for (size in sizes) {
            val w = (size.width * d).toInt()
            val h = (size.height * d).toInt()
            // A widget host, as the home screen's: Android applies a collection (the exam stack's pages) only inside one.
            val frame = android.appwidget.AppWidgetHostView(ctx).apply { setBackgroundColor(0xFF5C6F8A.toInt()) }
            val look = intent.getStringExtra("look")?.let { l -> Look.entries.firstOrNull { it.name.equals(l, true) } } ?: Look.load(context)
            val views = if (exam) ExamWidgetRenderer.build(context, Timetable.load(context), exams, date.atStartOfDay().plusMinutes(now.min.toLong()), size.width, size.height, look, unit)
                else WidgetRenderer.build(context, Timetable.load(context), now, size.width, size.height, look, date, exams)
            // --ez parcel true: as the home screen gets it, in a map by size and through a Parcel.
            val sent = if (!intent.getBooleanExtra("parcel", false)) views else android.os.Parcel.obtain().let { p ->
                RemoteViews(mapOf(size to views)).writeToParcel(p, 0)
                p.setDataPosition(0)
                RemoteViews(p).also { Log.i("UMTimetable", "parcelled widget: ${p.dataSize()} bytes"); p.recycle() }
            }
            var view = sent.apply(ctx, frame)
            frame.addView(view, FrameLayout.LayoutParams(w, h))
            // --ei fromW/fromH: the widget was that size before (as before a resize): its views first, these over them.
            if (intent.hasExtra("fromW")) {
                val fw = intent.getIntExtra("fromW", 146).toFloat()
                val fh = intent.getIntExtra("fromH", 211).toFloat()
                // --ei fromMin: and at that time of the day (a class in progress, say, before it ends).
                val thenMin = intent.getIntExtra("fromMin", now.min.toInt())
                val before = if (exam) ExamWidgetRenderer.build(context, Timetable.load(context), exams, date.atStartOfDay().plusMinutes(thenMin.toLong()), fw, fh, look, unit)
                    else WidgetRenderer.build(context, Timetable.load(context), Now(now.dow, thenMin.toFloat()), fw, fh, look, date, exams)
                frame.removeView(view)
                val old = before.apply(ctx, frame)
                frame.addView(old, FrameLayout.LayoutParams(w, h))
                sent.reapply(ctx, old)
                view = old
            }
            fun lay() {
                frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                frame.layout(0, 0, w, h)
            }
            lay()
            // The exam stack: --ei page N shows page N as a swipe would; --ez reapply true then applies the next
            // minute's views over it, as the home screen does, and logs whether the same page is still shown.
            view.findViewById<android.widget.StackView>(R.id.x_stack)?.takeIf { it.visibility == View.VISIBLE }?.let { stack ->
                repeat(intent.getIntExtra("page", 0)) { stack.showNext(); lay() }
                val before = stack.displayedChild
                fun reapply(minutes: Long) {
                    ExamWidgetRenderer.build(context, Timetable.load(context), exams, date.atStartOfDay().plusMinutes(now.min.toLong() + minutes), size.width, size.height, look, unit).reapply(ctx, view)
                    lay()
                }
                // --es gesture swipe|half|during|cancel: a finger on the stack, as on the home screen (swipe up a page;
                // half a swipe let go; half a swipe with the minute's views arriving under the finger; half a swipe the
                // home screen takes over). No taps: a tap here would send the page's PendingIntent for real (open Week).
                intent.getStringExtra("gesture")?.takeIf { it in setOf("swipe", "half", "during", "cancel") }?.let { g ->
                    val t0 = android.os.SystemClock.uptimeMillis()
                    val x = stack.width / 2f
                    val y0 = stack.height * 0.6f
                    fun ev(action: Int, dt: Long, y: Float) = android.view.MotionEvent.obtain(t0, t0 + dt, action, x, y, 0).also { stack.dispatchTouchEvent(it); it.recycle() }
                    ev(android.view.MotionEvent.ACTION_DOWN, 0, y0)
                    val to = if (g == "swipe") y0 - stack.height * 0.6f else y0 - stack.height * 0.2f
                    for (i in 1..6) {
                        ev(android.view.MotionEvent.ACTION_MOVE, i * 16L, y0 + (to - y0) * i / 6f)
                        if (g == "during" && i == 3) reapply(1)
                    }
                    ev(if (g == "cancel") android.view.MotionEvent.ACTION_CANCEL else android.view.MotionEvent.ACTION_UP, 120, to)
                    lay()
                }
                if (intent.getBooleanExtra("reapply", false)) reapply(1)
                Log.i("UMTimetable", "exam stack: ${stack.count} pages (adapter ${stack.adapter?.javaClass?.simpleName} ${stack.adapter?.count}), showing ${stack.displayedChild} (was $before), children ${stack.childCount}")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    for (i in 0 until stack.childCount) stack.getChildAt(i).let { c ->
                        Log.i("UMTimetable", "exam stack child $i ${c.javaClass.simpleName} vis ${c.visibility} alpha ${c.alpha} y ${c.translationY} kids ${(c as? android.view.ViewGroup)?.childCount}")
                    }
                }, 1400)
                if (intent.getBooleanExtra("bounds", false)) logBounds(stack, 0)
            }
            val name = "${if (exam) "exam" else "widget"}-${size.width.toInt()}x${size.height.toInt()}${if (dark) "-dark" else ""}"
            fun drawNow() {
                lay()
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                frame.draw(Canvas(bitmap))
                save(context, bitmap, name)
            }
            // A page swiped to slides in with StackView's animators: drawn once they've run.
            if (intent.getIntExtra("page", 0) > 0 || intent.hasExtra("gesture")) {
                val pending = goAsync()
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ drawNow(); pending.finish() }, 1500)
            } else drawNow()
        }
    }

    /** [page] shown on a hidden display, its [n]th long press taken, and the display's picture saved (see --ei hold). */
    private fun held(context: Context, page: View, view: String, dark: Boolean, n: Int) {
        val m = context.resources.displayMetrics
        val reader = android.media.ImageReader.newInstance(m.widthPixels, m.heightPixels, android.graphics.PixelFormat.RGBA_8888, 3)
        val display = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            .createVirtualDisplay("debug-held", m.widthPixels, m.heightPixels, m.densityDpi, reader.surface, android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
        val show = android.app.Presentation(page.context, display.display, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
        page.background?.let { show.window?.setBackgroundDrawable(it.constantState?.newDrawable()) }
        show.setContentView(page, android.view.ViewGroup.LayoutParams(m.widthPixels, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        show.show()
        val pending = goAsync()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        main.postDelayed({
            fun longs(v: View): List<View> = (if (v.isLongClickable && v !is android.widget.TextView) listOf(v) else emptyList()) +
                ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { longs(g.getChildAt(it)) } }.orEmpty())
            val all = longs(page).filter { it.isShown }
            Log.i("UMTimetable", "debug held: ${all.size} take a long press; ${n}: ${all.getOrNull(n)?.performLongClick()}")
            main.postDelayed({
                var last: android.media.Image? = null
                while (true) last = reader.acquireNextImage()?.also { last?.close() } ?: break
                last?.use { image ->
                    val plane = image.planes[0]
                    val wide = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, image.height, Bitmap.Config.ARGB_8888)
                    wide.copyPixelsFromBuffer(plane.buffer)
                    save(context, Bitmap.createBitmap(wide, 0, 0, image.width, image.height), "held-$view${if (dark) "-dark" else ""}")
                } ?: Log.i("UMTimetable", "debug held: nothing drawn")
                show.dismiss()
                display.release()
                reader.close()
                pending.finish()
            }, 1200)
        }, 900)
    }

    private fun logBounds(v: View, depth: Int) {
        val text = (v as? android.widget.TextView)?.text?.toString()?.take(24)?.let { " \"$it\" baseline ${v.baseline}" }.orEmpty()
        Log.i("bounds", "${"  ".repeat(depth)}${v.javaClass.simpleName} ${v.left},${v.top} ${v.width}x${v.height} measured ${v.measuredHeight}$text")
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) logBounds(v.getChildAt(i), depth + 1)
    }

    /** Made-up plans in the week drawn: study, the gym (every week), reading (none of them the user's). */
    private fun samplePlans(host: Host): List<Plan> {
        val palette = Plans.palette(Scheme.load(host.ui.context), host.ui.p.accent)
        val monday = host.dateOf(1)
        return listOf(
            Plan("s1", monday.plusDays(1), 10 * 60, 11 * 60, "Group study for the quiz", palette[0], 10),
            Plan("s2", monday.plusDays(2), 14 * 60, 16 * 60, "Gym", palette[3], weekly = true, from = monday.plusDays(2).minusWeeks(1)),
            Plan("s3", monday.plusDays(4), 11 * 60, 11 * 60 + 30, "Read chapter 3", palette[7], 0),
        )
    }

    /** Made-up grade items for the first three Spectrum courses: marks (one a scale word, one with feedback), a course total, unmarked items. */
    private fun sampleGrades(context: Context): List<org.json.JSONObject> {
        val ids = SpectrumStore.array(context, "courses").objects().map { it.getInt("id") }
        val courses = Timetable.load(context).courses.take(3)
        var id = 900_000
        val now = System.currentTimeMillis()
        fun item(c: Course, i: Int, name: String, kind: String, raw: Double?, max: Double, daysAgo: Int, word: String = "", feedback: String = "", total: Boolean = false) =
            org.json.JSONObject().put("id", id++).put("courseId", i).put("code", c.code).put("course", c.name).put("total", total)
                .put("name", name).put("kind", kind).put("raw", raw ?: org.json.JSONObject.NULL).put("max", max).put("word", word)
                .put("percent", "").put("feedback", feedback).put("gradedAt", if (raw == null) 0 else now - daysAgo * 86_400_000L).put("url", "")
        val out = mutableListOf<org.json.JSONObject>()
        // Each in the fold of the Spectrum course of the same place in the list.
        courses.getOrNull(0)?.let { c ->
            val i = ids.getOrElse(0) { 1 }
            out += item(c, i, "Quiz 1", "Quiz", 8.5, 10.0, 0)
            out += item(c, i, "Tutorial 1", "Assignment", 9.0, 10.0, 5, feedback = "<p>Good working, but show every step in question 3.</p>")
            out += item(c, i, "Quiz 2", "Quiz", null, 10.0, 0)
        }
        courses.getOrNull(1)?.let { c ->
            val i = ids.getOrElse(1) { 2 }
            out += item(c, i, "Lab 1", "Assignment", 18.0, 20.0, 8)
            out += item(c, i, "Course total", "", 18.0, 100.0, 8, total = true)
            out += item(c, i, "Lab 2", "Assignment", null, 20.0, 0)
        }
        courses.getOrNull(2)?.let { c ->
            out += item(c, ids.getOrElse(2) { 3 }, "Presentation", "Assignment", 1.0, 1.0, 2, word = "Pass")
        }
        return out
    }

    private fun sampleDue(context: Context, host: Host): View {
        val codes = Timetable.load(context).courses.map { it.code }.ifEmpty { listOf("ABC1001") }
        val now = System.currentTimeMillis()
        fun code(i: Int) = codes[i % codes.size]
        fun item(i: Int, name: String, inMin: Long) = org.json.JSONObject().put("code", code(i)).put("course", "").put("name", name)
            .put("due", now + inMin * 60_000L).put("overdue", inMin < 0).put("url", "")
        val due = listOf(
            item(0, "Lab 2 report", -90), item(1, "Quiz 3", 40),
            item(2, "Tutorial 4 submission", 12 * 60), item(0, "Project proposal", 10 * 1440),
        )
        fun session(i: Int, startMin: Long, lengthMin: Long, listed: Boolean) = org.json.JSONObject().put("code", code(i)).put("name", "Attendance OCC 1")
            .put("start", now + startMin * 60_000L).put("end", now + (startMin + lengthMin) * 60_000L).put("listed", listed).put("url", "")
        return SpectrumScreens.due(host, due, listOf(session(0, -20, 120, true), session(1, 50, 60, true), session(2, -10, 60, false)))
    }

    /** The cow and horse duel at steps of the pull (duel.png), the last with its spark half grown. */
    private fun duel(context: Context, dark: Boolean) {
        val c = ContextThemeWrapper(context, R.style.Theme_UMTimetable)
        val ui = Ui(c, Scheme.load(context).applyTo(if (dark) Palette.DARK else Palette.LIGHT), Fonts(c))
        // Drawing the sabers (to 0.5), then swinging in to the cross.
        val steps = listOf(0f, 0.15f, 0.3f, 0.42f, 0.55f, 0.7f, 0.85f, 1f)
        val view = DuelView(ui)
        view.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val pad = ui.dp(8)
        val sheet = Bitmap.createBitmap(view.measuredWidth + pad * 2, (view.measuredHeight + pad) * steps.size + pad, Bitmap.Config.ARGB_8888).apply { eraseColor(ui.p.ground) }
        val canvas = Canvas(sheet)
        steps.forEachIndexed { i, p ->
            view.progress = p
            view.sparkAge = if (p >= 1f) 0.35f else 2f
            canvas.save(); canvas.translate(pad.toFloat(), (pad + i * (view.measuredHeight + pad)).toFloat()); view.draw(canvas); canvas.restore()
        }
        save(context, sheet, "duel${if (dark) "-dark" else ""}")
    }

    /** The duel's loading loop (duelloop.png): a frame every 100 ms for 1.2 s, then [DuelView.finish]. */
    private fun duelLoop(context: Context) {
        val pending = goAsync()
        val c = ContextThemeWrapper(context, R.style.Theme_UMTimetable)
        val ui = Ui(c, Scheme.load(context).applyTo(Palette.LIGHT), Fonts(c))
        val view = DuelView(ui)
        view.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val frames = 14
        val cols = 2
        val w = view.measuredWidth; val h = view.measuredHeight
        val sheet = Bitmap.createBitmap(w * cols, h * ((frames + cols - 1) / cols), Bitmap.Config.ARGB_8888).apply { eraseColor(ui.p.ground) }
        val canvas = Canvas(sheet)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        view.loop()
        val start = android.os.SystemClock.uptimeMillis()
        for (i in 0 until frames) handler.postAtTime({
            if (i == 12) view.finish()
            canvas.save(); canvas.translate((i % cols * w).toFloat(), (i / cols * h).toFloat()); view.draw(canvas); canvas.restore()
            if (i == frames - 1) { view.stop(); save(context, sheet, "duelloop"); pending.finish() }
        }, start + i * 100L)
    }

    /**
     * The tab icons' animations as a contact sheet (tabicons.png): one row per icon, a frame every 80 ms
     * from the start. Drawn on a software canvas, so each animation runs on this thread.
     */
    /** The sign-in poster's fight ([DuelScene]) as a contact sheet: a frame every [step] ms, 0 to 5 s, on the poster's blue. */
    /** The poster's fight frame by frame at [fps] (cache/render/scene/), on the poster's blue, for a video of it. */
    private fun sceneFrames(context: Context, fps: Int) {
        val c = ContextThemeWrapper(context, R.style.Theme_UMTimetable)
        val ui = Ui(c, Palette.LIGHT, Fonts(c))
        val view = DuelView(ui, 0xFFF1F5FE.toInt(), 0xFF132B7C.toInt(), stage = true)
        val scene = DuelScene(view)
        val w = 960
        val h = 540
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val dir = File(context.cacheDir, "render/scene").apply { deleteRecursively(); mkdirs() }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // The fight, then a second as it ends (en garde).
        val frames = ((5600 + 1000) * fps / 1000)
        for (i in 0 until frames) {
            val t = (i * 1000f / fps).coerceAtMost(5600f)
            view.poses = scene.at(t)
            scene.sparkAt(t)?.let { (x, y, age) -> view.sparkStill(x, y, age) } ?: view.sparkStill(60f, 0f, 2f)
            bitmap.eraseColor(0xFF132B7C.toInt())
            view.draw(canvas)
            File(dir, "%04d.png".format(i)).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        Log.i("UMTimetable", "debug render: scene, $frames frames at $fps fps")
    }

    private fun scene(context: Context, step: Int) {
        val c = ContextThemeWrapper(context, R.style.Theme_UMTimetable)
        val ui = Ui(c, Palette.LIGHT, Fonts(c))
        val view = DuelView(ui, 0xFFF1F5FE.toInt(), 0xFF132B7C.toInt(), stage = true)
        val scene = DuelScene(view)
        val w = 480
        val h = 270
        val times = (0..5000 step step).toList()
        val cols = 4
        val rows = (times.size + cols - 1) / cols
        val sheet = Bitmap.createBitmap(w * cols, h * rows, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF132B7C.toInt()) }
        val canvas = Canvas(sheet)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val label = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8C7E9.toInt(); textSize = 22f }
        val grid = android.graphics.Paint().apply { color = 0xFF4E66A3.toInt(); style = android.graphics.Paint.Style.STROKE }
        for ((i, t) in times.withIndex()) {
            view.poses = scene.at(t.toFloat())
            scene.sparkAt(t.toFloat())?.let { (x, y, age) -> view.sparkStill(x, y, age) } ?: view.sparkStill(60f, 0f, 2f)
            canvas.save()
            canvas.translate((i % cols) * w.toFloat(), (i / cols) * h.toFloat())
            view.draw(canvas)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), grid)
            canvas.drawText("$t ms", 10f, 28f, label)
            canvas.restore()
        }
        save(context, sheet, "scene")
    }

    private fun tabIcons(context: Context) {
        val pending = goAsync()
        val ids = listOf(R.drawable.avd_tab_day, R.drawable.avd_tab_week, R.drawable.avd_tab_due, R.drawable.avd_tab_courses, R.drawable.avd_tab_settings)
        val times = (0..9).map { it * 80L }
        val cell = 120
        val sheet = Bitmap.createBitmap(cell * times.size, cell * ids.size, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFEEF1F4.toInt()) }
        val canvas = Canvas(sheet)
        val icons = ids.map { id ->
            (context.getDrawable(id) as android.graphics.drawable.AnimatedVectorDrawable).apply {
                setBounds(0, 0, cell - 24, cell - 24)
                setTint(0xFF141A22.toInt())
            }
        }
        // A first software draw moves each animation onto this thread; then start them together.
        val scratch = Canvas(Bitmap.createBitmap(cell, cell, Bitmap.Config.ARGB_8888))
        icons.forEach { it.start(); it.draw(scratch) }
        val start = android.os.SystemClock.uptimeMillis()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        times.forEachIndexed { col, t ->
            handler.postAtTime({
                icons.forEachIndexed { row, d ->
                    canvas.save()
                    canvas.translate(col * cell + 12f, row * cell + 12f)
                    d.draw(canvas)
                    canvas.restore()
                }
                if (col == times.lastIndex) {
                    save(context, sheet, "tabicons")
                    pending.finish()
                }
            }, start + t)
        }
    }

    private fun save(context: Context, bitmap: Bitmap, name: String) {
        val out = File(context.cacheDir, "render/$name.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i("UMTimetable", "debug render: ${out.name} ${bitmap.width}x${bitmap.height}")
    }

    private fun icon(context: Context) {
        val icon = context.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        // The themed (monochrome) layer exists from Android 13.
        for ((name, drawable) in listOf("icon" to icon, "icon-mono" to if (android.os.Build.VERSION.SDK_INT >= 33) icon.monochrome else null)) {
            val bitmap = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
            drawable?.apply { setBounds(0, 0, 432, 432); draw(Canvas(bitmap)) }
            save(context, bitmap, name)
        }
    }

    /**
     * Times what a page draw costs, averaged over [n] runs: `--ei bench 20`. Logs one line per item.
     * Each page is built, measured, laid out and drawn into a bitmap, as on screen.
     */
    private fun bench(context: Context, n: Int) {
        fun time(label: String, block: () -> Unit) {
            block() // warm-up
            val t0 = System.nanoTime()
            repeat(n) { block() }
            Log.i("UMTimetable", "bench %-22s %8.3f ms".format(label, (System.nanoTime() - t0) / 1e6 / n))
        }
        val c = ContextThemeWrapper(context, R.style.Theme_UMTimetable)
        val ui = Ui(c, Palette.LIGHT, Fonts(c))
        val width = context.resources.displayMetrics.widthPixels
        time("SecureStore token") { SpectrumStore.token(context) }
        time("signedIn") { SpectrumStore.signedIn(context) }
        time("read news.json") { SpectrumStore.array(context, "news") }
        time("Fonts()") { Fonts(c) }
        val news = SpectrumStore.array(context, "news").objects()
        val host0 = Host(c, ui)
        time("news: html → text") { for (a in news) RichText.spanned(host0, android.widget.TextView(c), a.optString("html"), "x") }
        time("news: Html.fromHtml") { for (a in news) android.text.Html.fromHtml(a.optString("html"), android.text.Html.FROM_HTML_MODE_COMPACT) }
        time("news: RichText.view") { for (a in news) RichText.view(host0, a.optString("html"), "k", "x", 5, expanded = mutableSetOf()) }
        time("news: html chars") { Log.i("UMTimetable", "news html total ${news.sumOf { it.optString("html").length }} chars, ${news.sumOf { Regex("(?i)<img").findAll(it.optString("html")).count() }} images") }
        run {
            var build = 0L; var measure = 0L; var draw = 0L
            repeat(n + 1) { i ->
                val t0 = System.nanoTime()
                // Courses with every fold open: each course's news and grades.
                val page = SpectrumScreens.courses(Host(c, ui).apply { expanded = object : HashSet<String>() { override fun contains(element: String) = true } })
                val frame = FrameLayout(c).apply { addView(page) }
                val t1 = System.nanoTime()
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
                val t2 = System.nanoTime()
                frame.draw(Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
                val t3 = System.nanoTime()
                if (i > 0) { build += t1 - t0; measure += t2 - t1; draw += t3 - t2 }
            }
            Log.i("UMTimetable", "bench courses (folds open) split: build %.2f, measure+layout %.2f, draw %.2f ms".format(build / 1e6 / n, measure / 1e6 / n, draw / 1e6 / n))
            // The same page redrawn, as after a tab switch or a sync with nothing new: the folds built once are kept.
            val host = Host(c, ui).apply { expanded = object : HashSet<String>() { override fun contains(element: String) = true } }
            time("courses redrawn (open)") {
                val frame = FrameLayout(c).apply { addView(SpectrumScreens.courses(host)) }
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
            }
            // And after a sync that found nothing new: the news and marks saved again as they were (that isn't timed).
            var sync = 0L
            repeat(n) {
                for (name in listOf("news", "grades")) SpectrumStore.read(context, name)?.let { SpectrumStore.write(context, name, it) }
                val t0 = System.nanoTime()
                val frame = FrameLayout(c).apply { addView(SpectrumScreens.courses(host)) }
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
                sync += System.nanoTime() - t0
            }
            Log.i("UMTimetable", "bench courses after a sync with nothing new (open) %.3f ms".format(sync / 1e6 / n))
        }
        val t = System.currentTimeMillis()
        time("x10 hm()") { repeat(10) { SpectrumStore.hm(t) } }
        time("x10 dayWord()") { repeat(10) { SpectrumStore.dayWord(t, t) } }
        time("x10 ui.text") { repeat(10) { ui.text("Hello", 14f) } }
        time("x10 ui.pressable") { repeat(10) { ui.pressable(ui.shape(ui.p.surface, 12f), 12f) } }
        time("x10 ui.shape") { repeat(10) { ui.shape(ui.p.surface, 12f, ui.p.line) } }
        time("x10 ui.icon") { repeat(10) { ui.icon(R.drawable.ic_file, ui.p.muted, 18f) } }
        time("x10 Regex compile") { repeat(10) { Regex("(?i)<img") } }
        time("x10 plain()") { for (a in news) SpectrumSync.plain(a.optString("html")) }
        time("widget render") { WidgetRenderer.build(context, Timetable.load(context), Now.current(), 320f, 420f) }
        // A week swipe: the Week page built for another week, laid out and drawn; then the grid's draw alone.
        run {
            val host = Host(c, ui)
            var build = 0L; var measure = 0L; var draw = 0L
            val canvas = Canvas(Bitmap.createBitmap(width, 4000, Bitmap.Config.ARGB_8888))
            var grid: WeekGrid? = null
            repeat(n + 1) { i ->
                host.weekShift = i % 8
                val t0 = System.nanoTime()
                val page = WeekScreen.build(host)
                val t1 = System.nanoTime()
                val frame = FrameLayout(c).apply { addView(page) }
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
                val t2 = System.nanoTime()
                frame.draw(canvas)
                val t3 = System.nanoTime()
                if (i > 0) { build += t1 - t0; measure += t2 - t1; draw += t3 - t2 }
                fun find(v: View): WeekGrid? = v as? WeekGrid ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
                grid = find(frame)
            }
            Log.i("UMTimetable", "bench week page built: build %.2f ms, measure+layout %.2f ms, draw %.2f ms".format(build / 1e6 / n, measure / 1e6 / n, draw / 1e6 / n))
            grid?.let { g -> time("week grid draw") { g.draw(canvas) } }
            // What a swipe does now: the same page shifted in place (a new grid in the carousel), laid out and drawn.
            host.weekShift = 0
            val page = WeekScreen.build(host)
            val frame = FrameLayout(c).apply { addView(page) }
            fun lay() {
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
            }
            lay()
            var shift = 0L; var layout = 0L; var paint = 0L
            repeat(n + 1) { i ->
                host.weekShift = i % 8 + 1
                val t0 = System.nanoTime()
                WeekScreen.shift(page, host, 1)
                val t1 = System.nanoTime()
                lay()
                val t2 = System.nanoTime()
                frame.draw(canvas)
                val t3 = System.nanoTime()
                (WeekScreen.grid(page)?.parent as? android.view.ViewGroup)?.let { box -> while (box.childCount > 1) box.removeViewAt(0) }
                if (i > 0) { shift += t1 - t0; layout += t2 - t1; paint += t3 - t2 }
            }
            Log.i("UMTimetable", "bench week swipe now: shift %.2f ms, measure+layout %.2f ms, draw %.2f ms".format(shift / 1e6 / n, layout / 1e6 / n, paint / 1e6 / n))
        }
        for (view in listOf("day", "week", "due", "files", "settings")) time("page $view") {
            val host = Host(c, ui)
            val page = when (view) {
                "week" -> WeekScreen.build(host)
                "due" -> SpectrumScreens.due(host)
                "files" -> SpectrumScreens.courses(host)
                "settings" -> SettingsSheet.build(host, c)
                else -> DayScreen.build(host, 1)
            }
            val frame = FrameLayout(c).apply { addView(page) }
            frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
            frame.draw(Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
        }
    }

    /** Just enough of MainActivity for the screens to build: cached data, no actions. */
    private class Host(private val context: Context, override val ui: Ui, private val at: Now? = null, private val scheme0: Scheme? = null) : SpectrumHost {
        override val timetable get() = scheme0?.let { Timetable.parse(Timetable.json(context)).recolored(it) } ?: Timetable.load(context)
        override fun now() = at ?: Now.current()
        override var weekShift = 0
        override fun render() = Unit
        override fun goDay(day: Int, dir: Int) = Unit
        override fun setView(view: String) = Unit
        override fun openSheet(course: Course, session: Session?) = Unit
        override fun openUrl(url: String) = Unit
        override fun openFile(file: org.json.JSONObject, folder: String) = Unit
        override fun showCourse(id: Int) = Unit
        override val look = Look.AUTO
        override fun setLook(look: Look) = Unit
        override val scheme get() = Scheme.load(context)
        override fun setScheme(scheme: Scheme) = Unit
        override val syncing = false
        override var openCourse: Int? = null
        override var openSection: Int? = null
        override fun showSection(id: Int) = Unit
        override var expanded: MutableSet<String> = mutableSetOf()
        override val folds = HashMap<Int, SpectrumScreens.Fold>()
        override val seenNews: Set<String> = context.getSharedPreferences("ui", Context.MODE_PRIVATE).getStringSet("newsSeen", emptySet()) ?: emptySet()
        override val seenGrades: Set<String> = context.getSharedPreferences("ui", Context.MODE_PRIVATE).getStringSet("gradesSeen", emptySet()) ?: emptySet()
        override fun courseContents(id: Int): org.json.JSONObject? = SpectrumStore.read(context, "contents-$id")?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        override fun courseError(id: Int): String? = null
        override fun signIn() = Unit
        override fun signOut(from: View?) = Unit
        override fun refresh() = Unit
        override fun openMaya(exams: Boolean) = Unit
        override fun openTimeEdit() = Unit
        override fun enableNotifications() = Unit
        override fun openAppSettings() = Unit
        override fun openDataSettings() = Unit
        override fun checkForUpdates() = Unit
    }
}
