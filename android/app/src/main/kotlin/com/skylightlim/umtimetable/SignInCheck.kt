package com.skylightlim.umtimetable

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import java.time.LocalDate

/**
 * The evening before a class day, with auto attendance on: is the app still signed in to Spectrum? Auto attendance
 * signs its hidden page in through Microsoft by itself, as long as Microsoft still knows the user (they said Yes to
 * "Stay signed in?"); once that has run out, a class can't be marked until they sign in again, and one student only
 * learnt so after the class. At 20:00 the same hidden page opens a light Spectrum page ([AutoAttendance.mark],
 * read only); if Microsoft wants the user, a notification says to sign in before the morning. Logged in the
 * attendance log.
 */
object SignInCheck {
    /** When: 20:00, minutes after midnight. */
    private const val AT = 20 * 60
    private const val PAGE = "${Spectrum.SITE}/user/preferences.php"

    /** The next 20:00 before a day with a class to mark, when auto attendance is on and the user signed in; else none. */
    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = SpectrumAlarmReceiver.intent(c, SpectrumAlarmReceiver.ACTION_SIGNIN)
        if (!AutoAttendance.enabled(c) || !SpectrumStore.signedIn(c)) return am.cancel(pi)
        val now = System.currentTimeMillis()
        for (offset in 0..7L) {
            val evening = LocalDate.now().plusDays(offset)
            val at = startOfDay(evening) + AT * 60_000L
            if (at > now && AutoAttendance.classes(c, evening.plusDays(1)).isNotEmpty()) return exactAlarm(am, at, pi)
        }
        am.cancel(pi)
    }

    /** The alarm came: the check, in auto attendance's short foreground service (Android lets it use the network). */
    fun fire(c: Context) {
        try {
            c.startForegroundService(Intent(c, AutoAttendanceService::class.java).putExtra(AutoAttendanceService.EXTRA_CHECK, true))
        } catch (e: Exception) {
            AttendanceLog.add(c, "sign-in check: no foreground service (${e.javaClass.simpleName})")
        }
        schedule(c)
    }

    /** The check itself, off the main thread: a notification when Microsoft wants the user to sign in again. */
    fun run(c: Context) {
        val answer = AutoAttendance.mark(c, PAGE, dry = true, openOnly = true)
        val error = answer.optString("error")
        AttendanceLog.add(c, "sign-in check: ${if (error.isEmpty()) "signed in" else error} (${answer.optString("pages")})")
        if (error != "signedout") return
        Notify.post(
            c, Notify.ATTENDANCE, "signin-check", "Sign in to Spectrum again",
            "Your sign-in has run out, so auto attendance can't mark tomorrow's classes. Tap to sign in, and say Yes to “Stay signed in?”.",
            Notify.openSpectrum(c, "${Spectrum.SITE}/my/"),
        )
    }
}
