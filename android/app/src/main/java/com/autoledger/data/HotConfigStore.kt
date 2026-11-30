package com.autoledger.data

import org.json.JSONObject

data class CreditBillPreset(
    val name: String,
    val provider: String,
    val repayDay: Int,
    val autoRepay: Boolean = false,
    val category: String = "购物"
)

data class HotUiConfig(
    val creditBillPresets: List<CreditBillPreset> = DEFAULT_CREDIT_PRESETS,
    val carrierPresets: List<String> = DEFAULT_CARRIER_PRESETS,
    val rechargePresetsYuan: List<Int> = DEFAULT_RECHARGE_PRESETS,
    val expenseCategories: List<String> = DEFAULT_CATEGORIES
) {
    companion object {
        val DEFAULT_CREDIT_PRESETS = listOf(
            CreditBillPreset("京东白条", "jd_baitiao", 11, false, "购物"),
            CreditBillPreset("抖音月付", "douyin_pay", 6, true, "购物"),
            CreditBillPreset("花呗", "huabei", 9, false, "购物"),
            CreditBillPreset("信用卡", "credit_card", 15, false, "购物")
        )
        val DEFAULT_CARRIER_PRESETS = listOf("中国移动", "中国联通", "中国电信", "中国广电")
        val DEFAULT_RECHARGE_PRESETS = listOf(30, 50, 100, 200)
        val DEFAULT_CATEGORIES = listOf(
            "餐饮", "交通", "购物", "日用", "居家", "娱乐",
            "医疗", "数码", "学习", "人情", "旅行", "理财", "其他"
        )
    }
}

/**
 * 服务端热更新 UI 预设与配置仓库：
 * 通过 `/api/app-update/rules` 下发的 `ui_config` 实时更新运营商、白条/月付预设、
 * 常用充值档位和分类列表，无需重新发 APK 即可生效。
 */
object HotConfigStore {
    @Volatile
    private var currentConfig: HotUiConfig = HotUiConfig()

    fun current(): HotUiConfig = currentConfig

    fun applyRemoteRulesJson(rawJson: String) {
        if (rawJson.isBlank()) return
        try {
            val root = JSONObject(rawJson)
            val ui = root.optJSONObject("ui_config") ?: return

            val credits = ui.optJSONArray("credit_bill_presets")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("name", "").trim()
                        val provider = o.optString("provider", "custom").trim().ifBlank { "custom" }
                        if (name.isNotEmpty()) {
                            add(
                                CreditBillPreset(
                                    name = name,
                                    provider = provider,
                                    repayDay = o.optInt("repay_day", 10).coerceIn(1, 28),
                                    autoRepay = o.optBoolean("auto_repay", false),
                                    category = o.optString("category", "购物").ifBlank { "购物" }
                                )
                            )
                        }
                    }
                }
            }.orEmpty().ifEmpty { HotUiConfig.DEFAULT_CREDIT_PRESETS }

            val carriers = ui.optJSONArray("carrier_presets")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "").trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }.orEmpty().ifEmpty { HotUiConfig.DEFAULT_CARRIER_PRESETS }

            val recharges = ui.optJSONArray("recharge_presets_yuan")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val v = arr.optInt(i, 0)
                        if (v > 0) add(v)
                    }
                }
            }.orEmpty().ifEmpty { HotUiConfig.DEFAULT_RECHARGE_PRESETS }

            val cats = ui.optJSONArray("expense_categories")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "").trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }.orEmpty().ifEmpty { HotUiConfig.DEFAULT_CATEGORIES }

            currentConfig = HotUiConfig(
                creditBillPresets = credits,
                carrierPresets = carriers,
                rechargePresetsYuan = recharges,
                expenseCategories = cats
            )
        } catch (_: Exception) {
            // 保持上次有效配置或默认预设，永不崩溃
        }
    }
}
