package com.autoledger.parser

import com.autoledger.data.LedgerDbHelper
import java.util.Calendar

object LocalClassifier {

    val CATEGORIES = listOf(
        "餐饮", "交通", "购物", "日用", "居家", "娱乐",
        "医疗", "数码", "学习", "人情", "旅行", "理财", "工资", "退款", "其他"
    )

    private val GENERIC_MERCHANTS = setOf(
        "", "快捷支付", "网上支付", "财付通", "微信支付", "支付宝", "云闪付", "工行卡动账", "招行卡动账"
    )

    private val RULES: List<Triple<List<String>, String, String>> = listOf(
        Triple(listOf("咖啡", "星巴克", "瑞幸", "luckin", "库迪", "蜜雪", "霸王茶姬", "喜茶", "奈雪", "茶百道", "奶茶", "古茗"), "餐饮", "饮品/咖啡"),
        Triple(listOf("麦当劳", "肯德基", "kfc", "汉堡", "必胜客", "海底捞", "老乡鸡", "沙县", "拉面", "牛肉面", "麻辣烫", "烧烤", "火锅", "饭店", "餐厅", "餐饮", "美食", "小吃", "早餐", "食堂", "面包", "烘焙", "外卖", "米线", "饺子", "面馆"), "餐饮", ""),
        Triple(listOf("滴滴", "打车", "出租车", "地铁", "公交", "通卡", "乘车", "铁路", "12306", "航空", "机票", "停车", "etc", "高速", "加油", "中石化", "中石油", "充电桩", "单车", "出行"), "交通", ""),
        Triple(listOf("超市", "便利店", "7-11", "711", "罗森", "全家", "美宜佳", "盒马", "山姆", "永辉", "大润发", "沃尔玛", "百货", "屈臣氏", "名创优品", "买菜"), "日用", "超市/日用采购"),
        Triple(listOf("淘宝", "天猫", "京东", "拼多多", "唯品会", "得物", "抖音", "优衣库", "迪卡侬", "服饰"), "购物", ""),
        Triple(listOf("电费", "水费", "燃气", "物业", "宽带", "移动", "联通", "电信", "话费", "房租", "电网"), "居家", "水电/话费/房租"),
        Triple(listOf("电影", "猫眼", "淘票票", "steam", "游戏", "bilibili", "b站", "爱奇艺", "腾讯视频", "优酷", "网易云", "音乐", "ktv", "健身"), "娱乐", ""),
        Triple(listOf("医院", "药房", "药店", "诊所", "体检", "牙科", "口腔", "挂号"), "医疗", "看病/买药"),
        Triple(listOf("apple", "苹果", "华为", "小米", "三星", "数码", "阿里云", "腾讯云"), "数码", ""),
        Triple(listOf("酒店", "宾馆", "民宿", "携程", "去哪儿", "飞猪", "亚朵", "全季", "汉庭", "门票"), "旅行", "")
    )

    fun isGenericMerchant(merchant: String): Boolean = merchant.trim() in GENERIC_MERCHANTS

    /**
     * 返回 Triple(category, purpose, purposeSource)
     */
    fun classify(
        db: LedgerDbHelper?,
        merchant: String,
        direction: String,
        occurredAt: Long,
        rawText: String = ""
    ): Triple<String, String, String> {
        val m = merchant.trim()

        // 1. 优先命中本地商户历史记忆
        if (db != null && !isGenericMerchant(m)) {
            val mem = db.getMerchantMemory(m)
            if (mem != null) {
                return Triple(mem.category, mem.purpose.ifBlank { m }, "memory")
            }
        }

        if (direction == "income") {
            val hay = "$m $rawText"
            return when {
                hay.contains("退款") || hay.contains("退回") -> Triple("收入", if (m.isNotBlank()) "${m}退款" else "消费退款", "auto")
                hay.contains("工资") || hay.contains("代发") -> Triple("收入", "工资收入", "auto")
                else -> Triple("收入", if (m.isNotBlank()) "${m}入账" else "收入", "auto")
            }
        }

        val hay = "$m $rawText".lowercase()
        for ((keywords, cat, defaultPurpose) in RULES) {
            if (keywords.any { hay.contains(it) }) {
                val purpose = when {
                    defaultPurpose.isNotBlank() -> defaultPurpose
                    cat == "餐饮" -> {
                        val meal = mealByHour(occurredAt)
                        if (!isGenericMerchant(m)) "$meal（$m）" else meal
                    }
                    !isGenericMerchant(m) -> m
                    else -> cat
                }
                return Triple(cat, purpose, "auto")
            }
        }

        return if (!isGenericMerchant(m)) {
            Triple("其他", m, "auto")
        } else {
            Triple("其他", "日常消费", "auto")
        }
    }

    private fun mealByHour(ts: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = ts }
        return when (cal.get(Calendar.HOUR_OF_DAY)) {
            in 5..9 -> "早餐"
            in 10..13 -> "午餐"
            in 14..16 -> "下午茶"
            in 17..20 -> "晚餐"
            else -> "夜宵"
        }
    }
}
