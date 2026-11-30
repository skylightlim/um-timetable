package com.skylightlim.umtimetable

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import java.time.LocalDateTime

/**
 * The exam countdown widget: the time to the next exam (or what's left of the one in progress), drawn by
 * [ExamWidgetRenderer]. [TimetableWidget]'s minute tick, boot and time-change handling re-render it too.
 */
class ExamWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = TimetableWidget.updateAll(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        render(context, manager, id)

    override fun onEnabled(context: Context) = TimetableWidget.scheduleTick(context)

    override fun onDisabled(context: Context) = TimetableWidget.stopTickIfNone(context)

    companion object {
        fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val timetable = Timetable.load(context)
            val exams = Exams.all(context)
            val at = LocalDateTime.now()
            manager.updateAppWidget(id, TimetableWidget.sized(manager, id) { w, h -> ExamWidgetRenderer.build(context, timetable, exams, at, w, h) })
        }
    }
}
