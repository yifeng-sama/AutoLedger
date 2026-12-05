package com.autoledger.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.autoledger.data.ScheduleBundle
import com.autoledger.data.ScheduleCalculator

/**
 * 为 2×2 桌面小组件安排非唤醒精确边界刷新（下课后 1 分钟 / 次日 00:01），
 * 避免受限于系统 30 分钟 updatePeriodMillis 导致刚下课仍显示旧课或跨零点未切换。
 */
object WidgetRefreshScheduler {
    const val ACTION_WIDGET_SCHEDULE_TICK = "com.autoledger.action.WIDGET_SCHEDULE_TICK"
    private const val REQ_CODE = 22025

    fun scheduleNext(context: Context, bundle: ScheduleBundle) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx) ?: return
        val ids = mgr.getAppWidgetIds(ComponentName(appCtx, CourseLedgerWidgetProvider::class.java))
        if (ids.isEmpty()) {
            cancel(appCtx)
            return
        }
        val alarmMgr = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = ScheduleCalculator.computeNextRefreshTimeMillis(bundle)
        val pi = buildPendingIntent(appCtx)
        runCatching {
            alarmMgr.setAndAllowWhileIdle(AlarmManager.RTC, triggerAt, pi)
        }
    }

    fun cancel(context: Context) {
        val appCtx = context.applicationContext
        val alarmMgr = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            appCtx,
            REQ_CODE,
            Intent(appCtx, CourseLedgerWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_SCHEDULE_TICK
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        alarmMgr.cancel(pi)
        pi.cancel()
    }

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, CourseLedgerWidgetProvider::class.java).apply {
            action = ACTION_WIDGET_SCHEDULE_TICK
        }
        return PendingIntent.getBroadcast(
            context,
            REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
