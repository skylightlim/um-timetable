package com.skylightlim.umtimetable

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The exam countdown widget: the time to the next exam (or what's left of the one in progress), drawn by
 * [ExamWidgetRenderer]. [TimetableWidget]'s minute tick, boot and time-change handling re-render it too.
 *
 * A tap on the time counts it in the next unit ([CountUnit]; each widget keeps its own); counting in seconds, it
 * re-renders every second while the screen is on ([drawSeconds]). A tap on an exam opens Week at its week.
 */
class ExamWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = TimetableWidget.updateAll(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        render(context, manager, id)

    override fun onEnabled(context: Context) = TimetableWidget.scheduleTick(context)

    override fun onDisabled(context: Context) {
        TimetableWidget.stopTickIfNone(context)
        keepTicking(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        uiPrefs(context).edit().apply { ids.forEach { remove(unitKey(it)) } }.apply()
        keepTicking(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TAP -> tap(context, intent)
            ACTION_SECOND -> drawSeconds(context)
        }
    }

    /**
     * A tap on the widget: on the time, the next unit (this widget only); on an exam, Week at its week; elsewhere,
     * Settings. The tap came from the home screen, which lets the app open a screen of its own as it does so.
     */
    private fun tap(c: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        when (intent.getStringExtra(EXTRA_DO)) {
            DO_CYCLE -> {
                if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val unit = unitOf(c, id).next()
                uiPrefs(c).edit().putString(unitKey(id), unit.name).apply()
                render(c, AppWidgetManager.getInstance(c), id)
                drawSeconds(c, now = false)
            }
            DO_WEEK -> intent.getStringExtra(EXTRA_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let {
                c.startActivity(weekIntent(c, it))
            }
            DO_SETTINGS -> c.startActivity(Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_VIEW, "settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    companion object {
        private const val ACTION_TAP = "com.skylightlim.umtimetable.EXAM_TAP"
        private const val ACTION_SECOND = "com.skylightlim.umtimetable.EXAM_SECOND"
        const val EXTRA_DO = "do"
        const val EXTRA_DATE = "date"
        const val DO_CYCLE = "cycle"
        const val DO_WEEK = "week"
        const val DO_SETTINGS = "settings"

        private fun unitKey(id: Int) = "examUnit.$id"

        /** The unit widget [id] counts in (days until its time is tapped). */
        fun unitOf(c: Context, id: Int): CountUnit =
            uiPrefs(c).getString(unitKey(id), null)?.let { n -> CountUnit.entries.firstOrNull { it.name == n } } ?: CountUnit.DAYS

        /** The seconds' drawing between alarms ([drawSeconds]), on the main thread, cancelled as a whole by its token. */
        private val ticker by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        private val TICKS = Any()

        /**
         * The widgets counting in seconds drawn now (unless [now] is false: they just were) and then every second up to
         * the next alarm, from this process: Android lets an app's exact alarm come no sooner than about 5 s after it's
         * set ([keepTicking]). The alarm's broadcast isn't held open meanwhile (an earlier version did, and a tap,
         * queued behind it, then took up to 5 s to change the unit). With none counting in seconds, or the screen
         * off, nothing more.
         */
        fun drawSeconds(c: Context, now: Boolean = true) {
            ticker.removeCallbacksAndMessages(TICKS)
            val manager = AppWidgetManager.getInstance(c)
            fun draw() = ids(c).filter { unitOf(c, it) == CountUnit.SECONDS }.forEach { render(c, manager, it) }
            if (now) draw()
            val until = keepTicking(c) ?: return
            val power = c.getSystemService(PowerManager::class.java)
            fun step() {
                val next = (System.currentTimeMillis() / 1000 + 1) * 1000 + 20
                if (next > until - 500) return
                ticker.postDelayed({ if (power.isInteractive) { draw(); step() } }, TICKS, next - System.currentTimeMillis())
            }
            step()
        }

        private fun ids(c: Context): IntArray = AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, ExamWidget::class.java))

        fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val timetable = Timetable.load(context)
            val exams = Exams.all(context)
            val at = LocalDateTime.now()
            val unit = unitOf(context, id)
            manager.updateAppWidget(id, TimetableWidget.sized(manager, id) { w, h -> ExamWidgetRenderer.build(context, timetable, exams, at, w, h, unit = unit, widgetId = id) })
        }

        /**
         * While a widget counts in seconds and the screen is on, the alarm for the next few seconds' drawing (5 s on, on
         * a whole second: Android's soonest), its time returned; else none, and null (the minute's tick,
         * [TimetableWidget.updateAll], calls this again, so seconds start again within a minute of the screen coming
         * on). Called after every render that could change it.
         */
        fun keepTicking(c: Context): Long? {
            val alarms = c.getSystemService(AlarmManager::class.java)
            val seconds = ids(c).any { unitOf(c, it) == CountUnit.SECONDS }
            if (!seconds || !c.getSystemService(PowerManager::class.java).isInteractive) {
                alarms.cancel(secondIntent(c))
                return null
            }
            val next = ((System.currentTimeMillis() + 5000) / 1000 + 1) * 1000 + 20
            if (alarms.canScheduleExactAlarms()) alarms.setExact(AlarmManager.RTC, next, secondIntent(c))
            else alarms.setWindow(AlarmManager.RTC, next, 1000, secondIntent(c))
            return next
        }

        private fun secondIntent(c: Context): PendingIntent = PendingIntent.getBroadcast(
            c, 1, Intent(c, ExamWidget::class.java).setAction(ACTION_SECOND),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun tapIntent(c: Context, id: Int) = Intent(c, ExamWidget::class.java).setAction(ACTION_TAP)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

        /** A tap on widget [id]'s time, alone on the page (not in the stack): the next unit. */
        fun cycle(c: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
            c, "exam-cycle-$id".hashCode(), tapIntent(c, id).putExtra(EXTRA_DO, DO_CYCLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** The stack's one tap, for widget [id]: each part of a page fills in what it does ([EXTRA_DO], [EXTRA_DATE]). */
        fun template(c: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
            c, "exam-stack-$id".hashCode(), tapIntent(c, id),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun weekIntent(c: Context, date: LocalDate) = Intent(c, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_WEEK_OF, date.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Week at the week of [date] (an exam's), for a tap outside the stack. */
        fun openWeek(c: Context, date: LocalDate): PendingIntent = PendingIntent.getActivity(
            c, "week-$date".hashCode(), weekIntent(c, date), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
