package com.autoledger.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Binder
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.autoledger.R
import com.autoledger.data.Prefs
import com.autoledger.data.ScheduleCache
import com.autoledger.data.ScheduleCalculator
import com.autoledger.data.WidgetCourseEntry
import kotlin.math.roundToInt

/**
 * 2×2 桌面小组件可滚动课程列表数据源：
 * - 不超过 2 节课时两节全部同时展示在卡片中区；
 * - 超过 2 节课时支持在桌面卡片内直接上下滑动查看全部课程。
 */
class CourseLedgerWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        return CourseRemoteViewsFactory(applicationContext, appWidgetId)
    }
}

private class CourseRemoteViewsFactory(
    private val context: Context,
    private val appWidgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    @Volatile
    private var entries: List<WidgetCourseEntry> = emptyList()

    @Volatile
    private var tone: String = "dark"

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        val identity = Binder.clearCallingIdentity()
        try {
            loadData()
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun loadData() {
        val prefs = Prefs(context)
        val cache = ScheduleCache(context)
        val bundle = cache.loadBundle(prefs.currentUserId)
        val appearance = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            WidgetPrefs(context).loadForWidget(appWidgetId)
        } else {
            WidgetPrefs(context).loadDefault()
        }
        tone = appearance.tone
        entries = ScheduleCalculator.computeWidgetCourseState(bundle).courses
    }

    override fun onDestroy() {
        entries = emptyList()
    }

    override fun getCount(): Int = entries.size

    override fun getViewAt(position: Int): RemoteViews {
        val item = entries.getOrNull(position) ?: return loadingView ?: fallbackRow()
        val rv = RemoteViews(context.packageName, R.layout.widget_course_item)

        val isLight = tone == "light"
        val primaryColor = if (isLight) Color.parseColor("#12161C") else Color.WHITE
        val secondaryColor = if (isLight) Color.parseColor("#3E4651") else Color.argb(214, 255, 255, 255)
        val barColor = runCatching { Color.parseColor(item.colorHex) }.getOrDefault(Color.parseColor("#68D9BA"))

        val displayTitle = if (item.nodeLabel.isNotBlank()) "${item.nodeLabel} ${item.title}" else item.title
        rv.setImageViewBitmap(R.id.iv_item_bar, renderItemBarBitmap(barColor))
        rv.setTextViewText(R.id.tv_item_title, displayTitle)
        rv.setTextColor(R.id.tv_item_title, primaryColor)
        rv.setTextViewText(R.id.tv_item_sub, item.subLine)
        rv.setTextColor(R.id.tv_item_sub, secondaryColor)
        rv.setOnClickFillInIntent(R.id.widget_course_row_root, Intent())
        return rv
    }

    private fun fallbackRow(): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_course_item)

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false

    private fun renderItemBarBitmap(colorInt: Int): Bitmap {
        val dm = context.resources.displayMetrics
        val w = (3.5f * dm.density).roundToInt().coerceAtLeast(5)
        val h = (32f * dm.density).roundToInt().coerceAtLeast(40)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorInt }
        val r = w / 2f
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, paint)
        return bmp
    }
}
