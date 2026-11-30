package com.skylightlim.umtimetable

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug only: fetches one course's raw core_course_get_contents reply into the app's
 * private storage, so its shape can be inspected with `adb shell run-as`.
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --ei course 141 [--ez offline true]
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es timetable clear|restore|apply
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es names fill
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es call core_course_get_contents --es params '{"courseid":151}'
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es attendance check|sync
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es timeedit build
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es automark dry [--ei cmid N]
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es automark alarm [--ei cmid N]
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es automark picture --es file qr.png
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es signin check
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es sync full
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es calendar try|find
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es haptic tick|back|cross|uncross
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es fake signin
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es mayaSite http://localhost:8765/
 *   adb shell am broadcast -n com.skylightlim.umtimetable/.DebugSpectrumReceiver --es account warm|forget [--es slot third] [--es link URL]
 */
class DebugSpectrumReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        // --es timetable clear|restore: an empty timetable, or none at all (as after clearing the app's data).
        // --es timetable apply: use files/timetable-pending.json (pushed with adb) as the app's timetable.
        // --es names fill: what each sync does with the cached course list (MayaImport.fillNames).
        if (intent.getStringExtra("names") == "fill") {
            MayaImport.fillNames(c, SpectrumStore.array(c, "courses"))
            TimetableWidget.updateAll(c)
            Log.i("UMTimetable", "debug: names ${Timetable.load(c).courses.joinToString { "${it.code}=${it.name}" }}")
            return
        }
        // --es account warm [--es slot third]: an other account's page (AccountService, in its slot's process; "second" if
        // no slot is given) opened as the scanner opens it, each state it reports logged ("debug: account state …"), then
        // let go after 40 s; with --es link URL, that link marked there too ("debug: account answer …"), let go after 100 s.
        // --es account forget [--es slot third]: OtherAccounts.forget, as Remove.
        val slot = OtherAccounts.SLOTS.firstOrNull { it.word == (intent.getStringExtra("slot") ?: "second") }
        when (intent.getStringExtra("account")) {
            "warm" -> {
                slot ?: return
                lateinit var link: AccountLink
                var sent = false
                link = AccountLink(c, slot) { state ->
                    Log.i("UMTimetable", "debug: account ${slot.word} state $state")
                    if (!sent && state != "loading") intent.getStringExtra("link")?.let { url ->
                        sent = true
                        link.mark(url) { Log.i("UMTimetable", "debug: account ${slot.word} answer $it") }
                    }
                }
                Log.i("UMTimetable", "debug: account ${slot.word} bind ${link.bind()}")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ link.unbind(); Log.i("UMTimetable", "debug: account ${slot.word} unbound") }, if (intent.hasExtra("link")) 100_000 else 40_000)
                return
            }
            "forget" -> {
                slot ?: return
                OtherAccounts.forget(c, slot)
                Log.i("UMTimetable", "debug: account ${slot.word} forgotten; name ${OtherAccounts.name(c, slot)}")
                return
            }
        }
        // --es fake signin: a made-up Spectrum sign-in and a saved file, to try Sign out without a real
        // account (keep the network off: Spectrum would refuse the token and sign the app out).
        if (intent.getStringExtra("fake") == "signin") {
            SecureStore.put(c, "token", "debug-fake-token")
            SpectrumStore.write(c, "debug-fake", "{}")
            Log.i("UMTimetable", "debug: fake sign-in, signedIn=${SpectrumStore.signedIn(c)}")
            return
        }
        intent.getStringExtra("timetable")?.let { mode ->
            val pending = File(c.filesDir, "timetable-pending.json")
            Timetable.setLocal(
                c,
                when (mode) {
                    "clear" -> """{"courses": {}, "sessions": []}"""
                    "apply" -> pending.readText().also { org.json.JSONObject(it); pending.delete() }
                    else -> null
                },
            )
            TimetableWidget.updateAll(c)
            AttendanceWatch.schedule(c)
            Log.i("UMTimetable", "debug: timetable $mode -> ${Timetable.load(c).sessions.size} classes")
            return
        }
        // --es maya import: run the importer on no_backup/maya/page.json (a MAYA page pushed with adb,
        // as {"html": "…"}) and use the result. The app itself never saves MAYA pages.
        // --es mayaSite http://localhost:8765/: the MAYA import against a stand-in MAYA served from the
        // computer (adb reverse tcp:8765 tcp:8765), to test the steps it takes by itself after sign-in.
        // Only works with the app in front: Android won't open a screen for an app in the background.
        intent.getStringExtra("mayaSite")?.let { site ->
            c.startActivity(Intent(c, MayaActivity::class.java).putExtra(MayaActivity.EXTRA_SITE, site).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (intent.getStringExtra("maya") == "import") {
            val latest = File(c.noBackupFilesDir, "maya/page.json").takeIf { it.exists() }
            val found = latest?.let { MayaImport.timetable(c, MayaImport.events(org.json.JSONObject(it.readText()).optString("html"))) }
            if (found != null) {
                Timetable.setLocal(c, found.json.toString())
                TimetableWidget.updateAll(c)
                AttendanceWatch.schedule(c)
            }
            Log.i("UMTimetable", "debug: MAYA import from ${latest?.name}: ${found?.classes ?: 0} classes, ${found?.courses ?: 0} courses, ${found?.weeks ?: 0} weeks, ${found?.lecturersKept ?: 0} lecturers kept")
            return
        }
        // --es call <function> --es params '<json>': any web service, as the user; the raw reply goes to
        // no_backup/spectrum/raw-call.json for inspection with run-as. Delete it afterwards.
        // --es attendance check: every course's attendance activities, whose AttendanceMatch thinks
        // each one is, and which it picks for each of the user's classes. Logged, nothing saved.
        // --es haptic tick|back|cross|uncross: one vibration at the chosen strength (Haptics). Android
        // ignores it while the app is in the background, but `dumpsys vibrator_manager` still lists it.
        intent.getStringExtra("haptic")?.let { kind ->
            val v = android.view.View(c)
            when (kind) {
                "back" -> Haptics.back(v)
                "cross" -> Haptics.threshold(v, true)
                "uncross" -> Haptics.threshold(v, false)
                else -> Haptics.tick(v)
            }
            Log.i("UMTimetable", "debug: haptic $kind at ${Haptics.level(c)}")
            return
        }
        // --es feedback files: Send feedback's attachments written (cache/feedback), not sent: logged as "feedback:".
        if (intent.getStringExtra("feedback") == "files") {
            Feedback.prepare(c).forEach { f -> Log.i("UMTimetable", "feedback: ${f.name} ${f.length()} bytes, ${f.readLines().size} lines") }
            return
        }
        // --es calendar find: which of the timetable's classes have an event of the app's in the calendar (read only), as
        // the class sheet's Edit in Google Calendar looks for them: logged as "calendar find".
        if (intent.getStringExtra("calendar") == "find") {
            val found = Timetable.load(c).sessions.map { s -> runCatching { CalendarExport.find(c, s, java.time.LocalDate.now()) }.getOrElse { "failed: $it" } }
            Log.i("UMTimetable", "calendar find: ${CalendarExport.added(c)} events kept; ${found.count { it is Long }} of ${found.size} classes found, ${found.toSet().size} different${found.filterIsInstance<String>().firstOrNull()?.let { "; $it" }.orEmpty()}")
            return
        }
        // --es calendar try: CalendarExport in a hidden calendar of its own on the phone (local, never synced), deleted
        // after: logged as "calendar try". Needs the calendar permission (pm grant).
        if (intent.getStringExtra("calendar") == "try") {
            val pending = goAsync()
            thread {
                runCatching { tryCalendar(c) }.onFailure { Log.i("UMTimetable", "calendar try: $it") }
                pending.finish()
            }
            return
        }
        // --es signin check: the evening's sign-in check now, as its alarm runs it (logged as "sign-in check: …" in
        // the attendance log; a notification only when Microsoft wants the user).
        if (intent.getStringExtra("signin") == "check") {
            SignInCheck.fire(context)
            return
        }
        // --es automark dry [--ei cmid N]: what auto attendance would find on an attendance activity's page
        // (today's first session's, or activity N's), without marking anything: logged as "automark dry".
        // --es automark alarm [--ei cmid N]: the same dry read, the way the real one runs: an exact alarm in
        // 15 s starts the foreground service (so it's tried with the app in the background). Logged to AttendanceLog.
        if (intent.getStringExtra("automark") == "alarm") {
            val cmid = intent.getIntExtra("cmid", 0)
            val url = if (cmid > 0) "${Spectrum.SITE}/mod/attendance/view.php?id=$cmid"
            else SpectrumStore.array(c, "attendance").objects().firstOrNull()?.optString("url") ?: return
            val pi = android.app.PendingIntent.getBroadcast(
                c, 7_001,
                Intent(c, SpectrumAlarmReceiver::class.java).setAction(SpectrumAlarmReceiver.ACTION_AUTOMARK).putExtra(AutoAttendanceService.EXTRA_DRY, url),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            exactAlarm(c.getSystemService(android.app.AlarmManager::class.java), System.currentTimeMillis() + 15_000, pi)
            Log.i("UMTimetable", "automark alarm: dry read of $url in 15 s")
            return
        }
        // --es automark picture --es file qr.png: reads that picture (pushed to the app's folder of shared storage,
        // /sdcard/Android/data/com.skylightlim.umtimetable/files/) as a page's picture is read for a session's QR
        // code, Spectrum untouched: logged as "automark picture" (the session, never the code's password).
        if (intent.getStringExtra("automark") == "picture") {
            val name = intent.getStringExtra("file") ?: return
            val pending = goAsync()
            Thread {
                try {
                    val bytes = java.io.File(c.getExternalFilesDir(null), name).readBytes()
                    val images = org.json.JSONArray().put(org.json.JSONObject().put("src", name).put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
                    val (code, found) = AutoAttendance.pageCode(images)
                    Log.i("UMTimetable", "automark picture: ${code?.let { "session ${it.sessid}, link to Spectrum: ${it.link().startsWith(Spectrum.SITE + "/mod/attendance/attendance.php?")}" } ?: "no code"}; $found")
                } catch (e: Exception) {
                    Log.i("UMTimetable", "automark picture: $e")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        if (intent.getStringExtra("automark") == "dry") {
            val pending = goAsync()
            val cmid = intent.getIntExtra("cmid", 0)
            Thread {
                try {
                    val url = if (cmid > 0) "${Spectrum.SITE}/mod/attendance/view.php?id=$cmid"
                    else SpectrumStore.array(c, "attendance").objects().firstOrNull()?.optString("url")
                    Log.i("UMTimetable", "automark dry: ${url?.let { AutoAttendance.mark(c, it, dry = true) } ?: "no attendance today; pass --ei cmid"}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // --es timeedit build: the timetable TimeEdit would give, compared with the app's (DebugTimeEdit).
        if (intent.getStringExtra("timeedit") == "build") {
            val pending = goAsync()
            DebugTimeEdit.build(c) { pending.finish() }
            return
        }
        // --es attendance sync: the background attendance check (SpectrumSync.run, attendanceOnly).
        // --es sync full: the full sync the app runs when it opens.
        if (intent.getStringExtra("attendance") == "sync" || intent.getStringExtra("sync") == "full") {
            val full = intent.getStringExtra("sync") == "full"
            val pending = goAsync()
            thread {
                try {
                    Log.i("UMTimetable", "debug: ${if (full) "full" else "attendance"} sync -> ${SpectrumSync.run(c, attendanceOnly = !full) ?: "ok"}")
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (intent.getStringExtra("attendance") == "check") {
            val pending = goAsync()
            thread {
                try {
                    val token = SpectrumStore.token(c) ?: error("not signed in")
                    val timetable = Timetable.load(c)
                    for (course in SpectrumStore.array(c, "courses").objects()) {
                        val code = course.getString("code")
                        val sections = Spectrum.call(token, "core_course_get_contents", mapOf("courseid" to course.getInt("id"), "options" to listOf(mapOf("name" to "modname", "value" to "attendance"), mapOf("name" to "excludecontents", "value" to true)))) as org.json.JSONArray
                        val modules = sections.objects().flatMap { (it.optJSONArray("modules") ?: org.json.JSONArray()).objects() }.filter { it.optString("modname") == "attendance" }
                        val list = modules.filter { it.optBoolean("uservisible", true) }.map { AttendanceMatch.Activity(it.getInt("id"), it.getInt("instance"), SpectrumSync.plain(it.optString("name"))) }
                        val classes = timetable.sessions.filter { it.course.code == code }
                        val occ = classes.firstOrNull()?.course?.occ ?: 0
                        Log.i("UMTimetable", "check $code occ $occ: ${modules.size} attendance activities, ${list.size} visible")
                        for (a in list) Log.i("UMTimetable", "check $code   ${AttendanceMatch.owner(a, list, occ, classes)}  ${a.name}")
                        for (s in classes) Log.i("UMTimetable", "check $code   day ${s.day} ${s.type} ${s.room} -> ${AttendanceMatch.pick(list, occ, s)?.name}")
                    }
                } catch (e: Exception) {
                    Log.w("UMTimetable", "check failed: ${e.message}")
                } finally {
                    pending.finish()
                }
            }
            return
        }
        intent.getStringExtra("call")?.let { fn ->
            @Suppress("UNCHECKED_CAST")
            val params = toKotlin(org.json.JSONObject(intent.getStringExtra("params") ?: "{}")) as Map<String, Any?>
            val pending = goAsync()
            thread {
                try {
                    val reply = Spectrum.call(SpectrumStore.token(c) ?: error("not signed in"), fn, params).toString()
                    File(c.noBackupFilesDir, "spectrum/raw-call.json").writeText(reply)
                    Log.i("UMTimetable", "debug: $fn ${reply.length} chars")
                } catch (e: Exception) {
                    Log.w("UMTimetable", "debug: $fn failed: ${e.message}")
                } finally {
                    pending.finish()
                }
            }
            return
        }
        val course = intent.getIntExtra("course", 0)
        val pending = goAsync()
        thread {
            try {
                val rawFile = File(c.noBackupFilesDir, "spectrum/raw-contents-$course.json")
                // --ez offline true re-formats the last raw reply without touching the network.
                val raw = if (intent.getBooleanExtra("offline", false)) rawFile.readText() else {
                    val token = SpectrumStore.token(c) ?: error("not signed in")
                    Spectrum.call(token, "core_course_get_contents", mapOf("courseid" to course)).toString().also { rawFile.writeText(it) }
                }
                // The format and Flexible sections' layout aren't in the raw reply: a full fetch (no offline) brings them.
                SpectrumStore.write(c, "contents-$course", if (intent.getBooleanExtra("offline", false)) SpectrumSync.normalizeContents(org.json.JSONArray(raw)).toString() else SpectrumSync.courseContents(c, course))
                Log.i("UMTimetable", "debug: course $course raw contents ${raw.length} chars")
            } catch (e: Exception) {
                Log.w("UMTimetable", "debug: course $course failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }

    /** See --es calendar try: added, updated, one event made someone else's (left alone), removed, the calendar deleted. */
    private fun tryCalendar(c: Context) {
        val prefs = uiPrefs(c)
        // The ids of the events in the user's own calendar, set aside (nothing here sees them) and put back after.
        val own = prefs.getString("calendarEvents", "[]")
        prefs.edit().putString("calendarEvents", "[]").commit()
        val lastCalendar = if (prefs.contains("calendarId")) prefs.getLong("calendarId", -1) else null
        val type = android.provider.CalendarContract.ACCOUNT_TYPE_LOCAL
        fun mine(uri: android.net.Uri) = uri.buildUpon()
            .appendQueryParameter(android.provider.CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(android.provider.CalendarContract.Calendars.ACCOUNT_NAME, "debug-try")
            .appendQueryParameter(android.provider.CalendarContract.Calendars.ACCOUNT_TYPE, type).build()
        val calendars = mine(android.provider.CalendarContract.Calendars.CONTENT_URI)
        val events = android.provider.CalendarContract.Events.CONTENT_URI
        val id = c.contentResolver.insert(calendars, android.content.ContentValues().apply {
            put("account_name", "debug-try"); put("account_type", type); put("name", "debug-try"); put("calendar_displayName", "debug-try")
            put("calendar_color", 0xFF888888.toInt()); put("calendar_access_level", 700); put("ownerAccount", "debug-try"); put("visible", 0); put("sync_events", 0)
        })!!.lastPathSegment!!.toLong()
        fun rows() = c.contentResolver.query(events, arrayOf("_id", "dtstart"), "calendar_id = ? AND deleted = 0", arrayOf("$id"), "dtstart")!!.use { q ->
            buildList { while (q.moveToNext()) add(q.getLong(0) to java.time.Instant.ofEpochMilli(q.getLong(1)).atZone(java.time.ZoneId.systemDefault()).toLocalDate()) }
        }
        try {
            val cal = CalendarExport.Calendar(id, "debug-try", "debug-try", google = false, primary = false)
            val t0 = System.currentTimeMillis()
            val put = CalendarExport.put(c, cal)
            val first = rows()
            Log.i("UMTimetable", "calendar try: put $put in ${System.currentTimeMillis() - t0} ms, ${first.size} rows, ${first.first().second} to ${first.last().second}, ${first.count { dayOff(it.second) }} on days off (exams)")
            val found = Timetable.load(c).sessions.map { CalendarExport.find(c, it, java.time.LocalDate.now()) }
            Log.i("UMTimetable", "calendar try: ${found.count { it != null }} of ${found.size} classes found, ${found.toSet().size} different, all in this calendar ${found.filterNotNull().all { it in first.map { r -> r.first } }}")
            val again = CalendarExport.put(c, cal)
            Log.i("UMTimetable", "calendar try: updated $again, ${rows().size} rows")
            c.contentResolver.update(android.content.ContentUris.withAppendedId(events, rows().first().first), android.content.ContentValues().apply { put("description", "someone else's") }, null, null)
            Log.i("UMTimetable", "calendar try: removed ${CalendarExport.remove(c)}, ${rows().size} left (1 someone else's), ids kept ${CalendarExport.added(c)}")
        } finally {
            c.contentResolver.delete(mine(android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Calendars.CONTENT_URI, id)), null, null)
            Log.i("UMTimetable", "calendar try: calendar deleted, ${rows().size} rows")
            prefs.edit().putString("calendarEvents", own).apply { if (lastCalendar == null) remove("calendarId") else putLong("calendarId", lastCalendar) }.commit()
        }
    }
}
