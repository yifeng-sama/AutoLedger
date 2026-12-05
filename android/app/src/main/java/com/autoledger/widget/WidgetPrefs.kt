package com.autoledger.widget

import android.content.Context

data class WidgetAppearanceConfig(
    val bgAlphaPercent: Int = 0,     // 0 = 全透明, 100 = 实色
    val tone: String = "dark",       // dark(浅字暗底) | light(深字亮底)
    val showBorder: Boolean = false
)

class WidgetPrefs(context: Context) {
    private val sp = context.getSharedPreferences("autoledger_widget_prefs", Context.MODE_PRIVATE)

    fun loadDefault(): WidgetAppearanceConfig {
        return WidgetAppearanceConfig(
            bgAlphaPercent = sp.getInt("default_alpha", 0).coerceIn(0, 100),
            tone = sp.getString("default_tone", "dark") ?: "dark",
            showBorder = sp.getBoolean("default_border", false)
        )
    }

    fun loadForWidget(appWidgetId: Int): WidgetAppearanceConfig {
        if (appWidgetId <= 0 || !sp.contains("w_${appWidgetId}_alpha")) {
            return loadDefault()
        }
        return WidgetAppearanceConfig(
            bgAlphaPercent = sp.getInt("w_${appWidgetId}_alpha", 0).coerceIn(0, 100),
            tone = sp.getString("w_${appWidgetId}_tone", "dark") ?: "dark",
            showBorder = sp.getBoolean("w_${appWidgetId}_border", false)
        )
    }

    fun saveDefault(config: WidgetAppearanceConfig) {
        sp.edit()
            .putInt("default_alpha", config.bgAlphaPercent.coerceIn(0, 100))
            .putString("default_tone", config.tone)
            .putBoolean("default_border", config.showBorder)
            .apply()
    }

    fun saveForWidget(appWidgetId: Int, config: WidgetAppearanceConfig, alsoUpdateDefault: Boolean = true) {
        val editor = sp.edit()
        if (appWidgetId > 0) {
            editor
                .putInt("w_${appWidgetId}_alpha", config.bgAlphaPercent.coerceIn(0, 100))
                .putString("w_${appWidgetId}_tone", config.tone)
                .putBoolean("w_${appWidgetId}_border", config.showBorder)
        }
        if (alsoUpdateDefault) {
            editor
                .putInt("default_alpha", config.bgAlphaPercent.coerceIn(0, 100))
                .putString("default_tone", config.tone)
                .putBoolean("default_border", config.showBorder)
        }
        editor.apply()
    }

    fun clearWidget(appWidgetId: Int) {
        if (appWidgetId <= 0) return
        sp.edit()
            .remove("w_${appWidgetId}_alpha")
            .remove("w_${appWidgetId}_tone")
            .remove("w_${appWidgetId}_border")
            .apply()
    }
}
