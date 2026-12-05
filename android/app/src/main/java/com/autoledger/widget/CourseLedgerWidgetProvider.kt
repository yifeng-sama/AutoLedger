package com.autoledger.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.autoledger.MainActivity
import com.autoledger.R
import com.autoledger.data.Prefs
import com.autoledger.data.ScheduleCache
import com.autoledger.data.ScheduleCalculator
import com.autoledger.notification.LedgerNotificationHelper
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 2×2 极简呼吸透明桌面小组件（款式 B）：
 * - 无任何文字阴影，保持通透干净的桌面观感；
 * - 顶栏：学期 / 预告 + 日期周几；
 * - 中部：课程颜色竖条 + 下节课名 + 教室 + 精确时间；
 * - 底栏：左「本月 ¥xxx」（点进首页），右「今日还有 N 门课 >」（点进日历->课表）。
 */
class CourseLedgerWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val act = intent.action ?: return
        if (act == WidgetRefreshScheduler.ACTION_WIDGET_SCHEDULE_TICK ||
            act == Intent.ACTION_DATE_CHANGED ||
            act == Intent.ACTION_TIME_CHANGED ||
            act == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            updateAllWidgets(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val wp = WidgetPrefs(context)
        for (id in appWidgetIds) {
            wp.clearWidget(id)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetRefreshScheduler.cancel(context)
    }

    companion object {

        fun updateAllWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context) ?: return
            val cn = ComponentName(context, CourseLedgerWidgetProvider::class.java)
            val ids = mgr.getAppWidgetIds(cn)
            if (ids.isEmpty()) return
            for (id in ids) {
                updateSingleWidget(context, mgr, id)
            }
        }

        fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val prefs = Prefs(context)
            val cache = ScheduleCache(context)
            val bundle = cache.loadBundle(prefs.currentUserId)
            val ledger = cache.loadLedgerSnapshot()
            val appearance = WidgetPrefs(context).loadForWidget(appWidgetId)

            val courseState = ScheduleCalculator.computeWidgetCourseState(bundle)
            val views = RemoteViews(context.packageName, R.layout.widget_compact_course_ledger)

            // 1. 背景图层：0% 且无边框时完全透明
            views.setImageViewBitmap(
                R.id.widget_bg_image,
                renderBgBitmap(context, appearance)
            )

            // 2. 字色基调（浅字 / 深字），零阴影
            val isLightTone = appearance.tone == "light"
            val primaryColor = if (isLightTone) Color.parseColor("#12161C") else Color.WHITE
            val secondaryColor = if (isLightTone) Color.parseColor("#3E4651") else Color.argb(214, 255, 255, 255)
            val mutedColor = if (isLightTone) Color.parseColor("#646D7A") else Color.argb(176, 255, 255, 255)
            val accentColor = if (isLightTone) Color.parseColor("#2457D6") else Color.parseColor("#7DB2FF")

            views.setTextViewText(R.id.tv_term, courseState.termName)
            views.setTextColor(R.id.tv_term, mutedColor)

            views.setTextViewText(R.id.tv_date_part, "${courseState.dateLabel} ")
            views.setTextColor(R.id.tv_date_part, mutedColor)

            views.setTextViewText(R.id.tv_weekday_part, courseState.weekdayLabel)
            views.setTextColor(R.id.tv_weekday_part, accentColor)

            // 中部可滚动课程列表（<=2节两节同屏展示，>2节支持上下滑动）；无课时显示兜底卡片
            if (courseState.courses.isNotEmpty()) {
                views.setViewVisibility(R.id.lv_widget_courses, View.VISIBLE)
                views.setViewVisibility(R.id.zone_course, View.GONE)
                val adapterIntent = Intent(context, CourseLedgerWidgetService::class.java).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
                }
                views.setRemoteAdapter(R.id.lv_widget_courses, adapterIntent)
            } else {
                views.setViewVisibility(R.id.lv_widget_courses, View.GONE)
                views.setViewVisibility(R.id.zone_course, View.VISIBLE)
                val barColor = parseSafeColor(courseState.colorHex, Color.parseColor("#68D9BA"))
                views.setImageViewBitmap(R.id.iv_course_bar, renderColorBarBitmap(context, barColor))
                views.setTextViewText(R.id.tv_course_title, courseState.courseTitle)
                views.setTextColor(R.id.tv_course_title, primaryColor)
                views.setTextViewText(R.id.tv_course_room, courseState.courseRoom)
                views.setTextColor(R.id.tv_course_room, secondaryColor)
                views.setTextViewText(R.id.tv_course_time, courseState.courseTime)
                views.setTextColor(R.id.tv_course_time, mutedColor)
            }

            val hideMoney = ledger.hideAmounts || prefs.hideAmounts
            val spendLabel = if (hideMoney) {
                "本月 ¥••••"
            } else {
                val cents = ledger.monthNetExpenseCents
                val yuanStr = if (cents % 100L == 0L) {
                    (cents / 100L).toString()
                } else {
                    String.format(Locale.US, "%.0f", cents / 100.0)
                }
                "本月 ¥$yuanStr"
            }
            views.setTextViewText(R.id.tv_month_spend, spendLabel)
            views.setTextColor(R.id.tv_month_spend, secondaryColor)

            views.setTextViewText(R.id.tv_course_footer, courseState.footerText)
            views.setTextColor(R.id.tv_course_footer, mutedColor)

            // 3. 点击热区绑定：
            //    - 点顶部/课表行/底部课表文字 -> 直接打开 AutoLedger「日历与规划 -> 课表」
            val openScheduleIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(LedgerNotificationHelper.EXTRA_OPEN_TAB, 1)
                putExtra(LedgerNotificationHelper.EXTRA_OPEN_CALENDAR_SUBTAB, 1)
            }
            val openSchedulePi = PendingIntent.getActivity(
                context,
                appWidgetId * 10 + 1,
                openScheduleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.zone_header, openSchedulePi)
            views.setOnClickPendingIntent(R.id.zone_course, openSchedulePi)
            views.setOnClickPendingIntent(R.id.tv_course_footer, openSchedulePi)
            views.setPendingIntentTemplate(R.id.lv_widget_courses, openSchedulePi)

            //    - 点左下方「本月 ¥xxx」 -> 直接打开 AutoLedger 首页月账单
            val openHomeIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(LedgerNotificationHelper.EXTRA_OPEN_TAB, 0)
            }
            val openHomePi = PendingIntent.getActivity(
                context,
                appWidgetId * 10 + 2,
                openHomeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.tv_month_spend, openHomePi)

            appWidgetManager.updateAppWidget(appWidgetId, views)
            if (courseState.courses.isNotEmpty()) {
                appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.lv_widget_courses)
            }
            WidgetRefreshScheduler.scheduleNext(context, bundle)
        }

        private fun parseSafeColor(hex: String, fallback: Int): Int {
            return runCatching { Color.parseColor(hex) }.getOrDefault(fallback)
        }

        private fun renderBgBitmap(context: Context, cfg: WidgetAppearanceConfig): Bitmap {
            val dm = context.resources.displayMetrics
            val w = (180 * dm.density).roundToInt().coerceAtLeast(180)
            val h = (180 * dm.density).roundToInt().coerceAtLeast(180)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val alpha255 = (cfg.bgAlphaPercent.coerceIn(0, 100) * 255f / 100f).roundToInt()
            if (alpha255 <= 0 && !cfg.showBorder) {
                return bmp // 纯透明
            }
            val radius = 22f * dm.density
            val rect = RectF(1f, 1f, w - 1f, h - 1f)
            if (alpha255 > 0) {
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (cfg.tone == "light") {
                        Color.argb(alpha255, 255, 255, 255)
                    } else {
                        Color.argb(alpha255, 34, 36, 40)
                    }
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(rect, radius, radius, fillPaint)
            }
            if (cfg.showBorder) {
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (cfg.tone == "light") {
                        Color.argb(38, 15, 23, 42)
                    } else {
                        Color.argb(56, 255, 255, 255)
                    }
                    style = Paint.Style.STROKE
                    strokeWidth = (1f * dm.density).coerceAtLeast(1.5f)
                }
                canvas.drawRoundRect(rect, radius, radius, strokePaint)
            }
            return bmp
        }

        private fun renderColorBarBitmap(context: Context, colorInt: Int): Bitmap {
            val dm = context.resources.displayMetrics
            val w = (4 * dm.density).roundToInt().coerceAtLeast(6)
            val h = (52 * dm.density).roundToInt().coerceAtLeast(60)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorInt }
            val r = w / 2f
            canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, paint)
            return bmp
        }
    }
}
