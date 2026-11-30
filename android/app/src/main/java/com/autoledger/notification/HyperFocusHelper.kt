package com.autoledger.notification

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.autoledger.R
import com.autoledger.data.LocalTransaction
import org.json.JSONArray
import org.json.JSONObject

/**
 * 小米澎湃 OS (HyperOS 2 焦点通知 / HyperOS 3 超级岛 HyperIsland) 原生协议封装。
 * 严格遵循 miui.focus.param (param_v2 + param_island + baseInfo + picInfo + textButton)、
 * miui.focus.pics（Bitmap 实体图标，规避跨进程 adaptive-icon 解析失败）、miui.focus.actions
 * 及 miui.island.firstFloat / miui.enableFloat 规范；非小米或未授权设备安全降级。
 */
object HyperFocusHelper {

    private const val PIC_APP_KEY = "miui.focus.pic_app"
    private const val ACTION_CONFIRM_KEY = "miui.focus.action_confirm"
    private const val ACTION_EDIT_KEY = "miui.focus.action_edit"
    private const val ACTION_UNDO_KEY = "miui.focus.action_undo"
    private const val ACTION_OTP_PULL_KEY = "miui.focus.action_otp_pull"
    private const val ACTION_OTP_DISMISS_KEY = "miui.focus.action_otp_dismiss"
    private const val ACTION_PICKUP_DONE_KEY = "miui.focus.action_pickup_done"
    private const val ACTION_PICKUP_OPEN_KEY = "miui.focus.action_pickup_open"
    private const val FOCUS_PROTOCOL_SETTING = "notification_focus_protocol"

    fun isXiaomiFamily(): Boolean {
        return Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("Redmi", ignoreCase = true) ||
            Build.BRAND.equals("Xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("POCO", ignoreCase = true)
    }

    fun hasSystemFocusPermission(context: Context): Boolean {
        return try {
            val uri = Uri.parse("content://miui.statusbar.notification.public")
            val extras = Bundle().apply { putString("package", context.packageName) }
            val result = context.contentResolver.call(uri, "canShowFocus", null, extras)
            result?.getBoolean("canShowFocus", false) ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 使用公开 Settings.System API 读取澎湃焦点协议版本（不受 Android 14~16 隐藏 API 限制）：
     * - HyperOS 3 超级岛设备返回 >= 3
     * - HyperOS 1/2 焦点通知设备返回 1 或 2
     * - 非澎湃设备返回 0
     */
    fun getFocusProtocolVersion(context: Context): Int {
        return try {
            Settings.System.getInt(context.contentResolver, FOCUS_PROTOCOL_SETTING, 0)
        } catch (_: Exception) {
            0
        }
    }

    @SuppressLint("PrivateApi")
    fun isSupportSuperIsland(context: Context? = null): Boolean {
        if (context != null && getFocusProtocolVersion(context) >= 3) {
            return true
        }
        return try {
            val cls = Class.forName("android.os.SystemProperties")
            val method = cls.getDeclaredMethod("getBoolean", String::class.java, Boolean::class.java)
            (method.invoke(null, "persist.sys.feature.island", false) as? Boolean) ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 将应用图标（XML adaptive-icon）渲染为圆角 Bitmap Icon，避免澎湃 SystemUI 跨进程加载 XML 失败。
     */
    private fun createRoundedAppIcon(context: Context, sizePx: Int = 128, cornerRadius: Float = 28f): Icon {
        return try {
            val drawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                ?: return Icon.createWithResource(context, R.mipmap.ic_launcher)
            val src = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val srcCanvas = Canvas(src)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(srcCanvas)

            val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val outCanvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            outCanvas.drawRoundRect(RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()), cornerRadius, cornerRadius, paint)
            Icon.createWithBitmap(out)
        } catch (_: Exception) {
            Icon.createWithResource(context, R.mipmap.ic_launcher)
        }
    }

    private fun createActionBitmapIcon(context: Context, tintColor: Int = 0xFFFFFFFF.toInt(), sizePx: Int = 64): Icon {
        return try {
            val drawable = ContextCompat.getDrawable(context, R.drawable.ic_notification)?.mutate()
                ?: return Icon.createWithResource(context, R.drawable.ic_notification)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val pad = (sizePx * 0.12f).toInt()
            drawable.setBounds(pad, pad, sizePx - pad, sizePx - pad)
            drawable.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
            drawable.draw(canvas)
            Icon.createWithBitmap(bmp)
        } catch (_: Exception) {
            Icon.createWithResource(context, R.drawable.ic_notification)
        }
    }

    fun attachHyperFocusExtras(
        context: Context,
        tx: LocalTransaction,
        title: String,
        body: String,
        confirmPi: PendingIntent,
        editActivityPi: PendingIntent,
        undoPi: PendingIntent,
        targetExtras: Bundle
    ) {
        val protocolVersion = if (isSupportSuperIsland(context)) 3 else 1
        val focusJson = buildFocusParamJson(
            channel = tx.channel,
            direction = tx.direction,
            amountText = tx.formattedAmount(),
            category = tx.category,
            merchant = tx.merchant,
            purpose = tx.purpose,
            title = title,
            body = body,
            protocolVersion = protocolVersion
        )

        val appIcon = createRoundedAppIcon(context)
        val notifIcon = createActionBitmapIcon(context)

        val picsBundle = Bundle().apply {
            putParcelable(PIC_APP_KEY, appIcon)
        }

        val actionsBundle = Bundle().apply {
            putParcelable(
                ACTION_CONFIRM_KEY,
                Notification.Action.Builder(notifIcon, "确认无误", confirmPi).build()
            )
            putParcelable(
                ACTION_EDIT_KEY,
                Notification.Action.Builder(notifIcon, "修改目的", editActivityPi).build()
            )
            putParcelable(
                ACTION_UNDO_KEY,
                Notification.Action.Builder(notifIcon, "误记撤销", undoPi).build()
            )
        }

        targetExtras.putBundle("miui.focus.pics", picsBundle)
        targetExtras.putBundle("miui.focus.actions", actionsBundle)
        targetExtras.putString("miui.focus.param", focusJson)
        targetExtras.putString("miui.focus.ticker", title)
        targetExtras.putBoolean("miui.island.updateNoFloat", false)
        targetExtras.putBoolean("miui.island.firstFloat", true)
        targetExtras.putBoolean("miui.enableFloat", true)
    }

    internal fun buildFocusParamJson(
        channel: String,
        direction: String,
        amountText: String,
        category: String,
        merchant: String,
        purpose: String,
        title: String,
        body: String,
        protocolVersion: Int = 3
    ): String {
        val accentLight = when (channel) {
            "wechat" -> "#07C160"
            "alipay" -> "#1677FF"
            else -> "#2563EB"
        }
        val accentDark = when (channel) {
            "wechat" -> "#4ADE80"
            "alipay" -> "#60A5FA"
            else -> "#60A5FA"
        }
        val sign = if (direction == "income") "+" else "-"
        val channelLabel = when (channel) {
            "wechat" -> "微信"
            "alipay" -> "支付宝"
            "sms_icbc" -> "工行"
            "sms_cmb" -> "招行"
            else -> "记账"
        }
        val shortMerchant = merchant.ifBlank { purpose.ifBlank { channelLabel } }.take(10)

        val baseInfo = JSONObject().apply {
            put("type", 1)
            put("title", title)
            put("subTitle", category)
            put("content", body.replace("\n", " · "))
            put("colorTitle", accentLight)
            put("colorTitleDark", accentDark)
            put("showDivider", true)
        }

        val textButtons = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", "确认无误")
                    put("actionBgColor", "#16A34A")
                    put("actionBgColorDark", "#15803D")
                    put("actionTitleColor", "#FFFFFF")
                    put("actionTitleColorDark", "#FFFFFF")
                    put("actionIntentType", 2)
                    put("actionIntent", ACTION_CONFIRM_KEY)
                    put("action", ACTION_CONFIRM_KEY)
                }
            )
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", "修改目的")
                    put("actionBgColor", "#2563EB")
                    put("actionBgColorDark", "#1D4ED8")
                    put("actionTitleColor", "#FFFFFF")
                    put("actionTitleColorDark", "#FFFFFF")
                    put("actionIntentType", 1)
                    put("actionIntent", ACTION_EDIT_KEY)
                    put("action", ACTION_EDIT_KEY)
                }
            )
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", "误记撤销")
                    put("actionBgColor", "#E2E8F0")
                    put("actionBgColorDark", "#334155")
                    put("actionTitleColor", "#334155")
                    put("actionTitleColorDark", "#E2E8F0")
                    put("actionIntentType", 2)
                    put("actionIntent", ACTION_UNDO_KEY)
                    put("action", ACTION_UNDO_KEY)
                }
            )
        }

        val bigIslandArea = JSONObject().apply {
            put(
                "imageTextInfoLeft",
                JSONObject().apply {
                    put("type", 1)
                    put(
                        "picInfo",
                        JSONObject().apply {
                            put("type", 1)
                            put("pic", PIC_APP_KEY)
                        }
                    )
                    put(
                        "textInfo",
                        JSONObject().apply {
                            put("title", shortMerchant)
                            put("content", category)
                        }
                    )
                }
            )
            put(
                "imageTextInfoRight",
                JSONObject().apply {
                    put("type", 2)
                    put(
                        "textInfo",
                        JSONObject().apply {
                            put("title", "$sign¥$amountText")
                            put("content", channelLabel)
                            put("showHighlightColor", true)
                        }
                    )
                }
            )
        }

        val smallIslandArea = JSONObject().apply {
            put(
                "picInfo",
                JSONObject().apply {
                    put("type", 1)
                    put("pic", PIC_APP_KEY)
                }
            )
        }

        val paramIsland = JSONObject().apply {
            put("islandProperty", 1)
            put("islandPriority", 2)
            put("islandOrder", false)
            put("islandTimeout", 180)
            put("dismissIsland", false)
            put("needCloseAnimation", true)
            put("highlightColor", accentLight)
            put("bigIslandArea", bigIslandArea)
            put("smallIslandArea", smallIslandArea)
        }

        val paramV2 = JSONObject().apply {
            put("protocol", protocolVersion)
            put("business", "autoledger_pay")
            put("updatable", true)
            put("reopen", "close")
            put("ticker", "$channelLabel $sign¥$amountText")
            put("tickerPic", PIC_APP_KEY)
            put("enableFloat", true)
            put("isShowNotification", true)
            put("islandFirstFloat", true)
            put("timeout", 3) // 单位：分钟
            put("aodTitle", "$channelLabel $sign¥$amountText")
            put("aodPic", PIC_APP_KEY)
            put("picInfo", JSONObject().apply { put("type", 1); put("pic", PIC_APP_KEY) })
            put("baseInfo", baseInfo)
            put("textButton", textButtons)
            put("param_island", paramIsland)
        }

        return JSONObject().apply {
            put("param_v2", paramV2)
            put("isShowNotification", true)
        }.toString()
    }

    /**
     * 加密验证码到达澎湃 OS 焦点通知 + 超级岛协议。
     */
    fun attachOtpHyperFocusExtras(
        context: Context,
        sourceDevice: String,
        remainingSeconds: Int,
        title: String,
        body: String,
        pullPi: PendingIntent,
        dismissPi: PendingIntent,
        targetExtras: Bundle
    ) {
        val protocolVersion = if (isSupportSuperIsland(context)) 3 else 1
        val focusJson = buildOtpFocusParamJson(
            sourceDevice = sourceDevice,
            remainingSeconds = remainingSeconds,
            title = title,
            body = body,
            protocolVersion = protocolVersion
        )

        val appIcon = createRoundedAppIcon(context)
        val notifIcon = createActionBitmapIcon(context)

        val picsBundle = Bundle().apply {
            putParcelable(PIC_APP_KEY, appIcon)
        }
        val actionsBundle = Bundle().apply {
            putParcelable(
                ACTION_OTP_PULL_KEY,
                Notification.Action.Builder(notifIcon, "拉取解码复制", pullPi).build()
            )
            putParcelable(
                ACTION_OTP_DISMISS_KEY,
                Notification.Action.Builder(notifIcon, "不拉取·关闭", dismissPi).build()
            )
        }

        targetExtras.putBundle("miui.focus.pics", picsBundle)
        targetExtras.putBundle("miui.focus.actions", actionsBundle)
        targetExtras.putString("miui.focus.param", focusJson)
        targetExtras.putString("miui.focus.ticker", title)
        targetExtras.putBoolean("miui.island.updateNoFloat", false)
        targetExtras.putBoolean("miui.island.firstFloat", true)
        targetExtras.putBoolean("miui.enableFloat", true)
    }

    internal fun buildOtpFocusParamJson(
        sourceDevice: String,
        remainingSeconds: Int,
        title: String,
        body: String,
        protocolVersion: Int = 3
    ): String {
        val accentLight = "#0D9488"
        val accentDark = "#2DD4BF"
        val shortSource = sourceDevice.ifBlank { "发件机" }.take(10)
        val ttlSec = remainingSeconds.coerceIn(30, 600)
        val ttlMin = ((ttlSec + 59) / 60).coerceAtLeast(1)

        val baseInfo = JSONObject().apply {
            put("type", 1)
            put("title", title)
            put("subTitle", "ChaCha20加密")
            put("content", body.replace("\n", " · "))
            put("colorTitle", accentLight)
            put("colorTitleDark", accentDark)
            put("showDivider", true)
        }

        val textButtons = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", "拉取解码复制")
                    put("actionBgColor", "#0D9488")
                    put("actionBgColorDark", "#0F766E")
                    put("actionTitleColor", "#FFFFFF")
                    put("actionTitleColorDark", "#FFFFFF")
                    put("actionIntentType", 1)
                    put("actionIntent", ACTION_OTP_PULL_KEY)
                    put("action", ACTION_OTP_PULL_KEY)
                }
            )
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", "不拉取·关闭")
                    put("actionBgColor", "#E2E8F0")
                    put("actionBgColorDark", "#334155")
                    put("actionTitleColor", "#334155")
                    put("actionTitleColorDark", "#E2E8F0")
                    put("actionIntentType", 2)
                    put("actionIntent", ACTION_OTP_DISMISS_KEY)
                    put("action", ACTION_OTP_DISMISS_KEY)
                }
            )
        }

        val bigIslandArea = JSONObject().apply {
            put(
                "imageTextInfoLeft",
                JSONObject().apply {
                    put("type", 1)
                    put(
                        "picInfo",
                        JSONObject().apply {
                            put("type", 1)
                            put("pic", PIC_APP_KEY)
                        }
                    )
                    put(
                        "textInfo",
                        JSONObject().apply {
                            put("title", "新验证码")
                            put("content", shortSource)
                        }
                    )
                }
            )
            put(
                "textInfo",
                JSONObject().apply {
                    put("title", "待拉取")
                    put("content", "${ttlSec}s销毁")
                    put("showHighlightColor", true)
                }
            )
        }

        val smallIslandArea = JSONObject().apply {
            put(
                "picInfo",
                JSONObject().apply {
                    put("type", 1)
                    put("pic", PIC_APP_KEY)
                }
            )
        }

        val paramIsland = JSONObject().apply {
            put("islandProperty", 1)
            put("islandPriority", 2)
            put("islandOrder", false)
            put("islandTimeout", ttlSec)
            put("dismissIsland", false)
            put("needCloseAnimation", true)
            put("highlightColor", accentLight)
            put("bigIslandArea", bigIslandArea)
            put("smallIslandArea", smallIslandArea)
        }

        val paramV2 = JSONObject().apply {
            put("protocol", protocolVersion)
            put("business", "autoledger_otp")
            put("updatable", true)
            put("reopen", "close")
            put("ticker", "新验证码 · $shortSource")
            put("tickerPic", PIC_APP_KEY)
            put("enableFloat", true)
            put("isShowNotification", true)
            put("islandFirstFloat", true)
            put("timeout", ttlMin) // 单位：分钟
            put("aodTitle", "新加密验证码")
            put("aodPic", PIC_APP_KEY)
            put("picInfo", JSONObject().apply { put("type", 1); put("pic", PIC_APP_KEY) })
            put("baseInfo", baseInfo)
            put("textButton", textButtons)
            put("param_island", paramIsland)
        }

        return JSONObject().apply {
            put("param_v2", paramV2)
            put("isShowNotification", true)
        }.toString()
    }

    /**
     * 未取快递常驻澎湃 OS 焦点通知 + 超级岛 (HyperIsland) 协议：
     * - 采用标准 V3 LEFT_TEXT 布局（左侧 imageTextInfoLeft + 右侧 bigIslandArea.textInfo）与 Bitmap 图标；
     * - 完整写入 miui.island.firstFloat / miui.island.updateNoFloat / miui.enableFloat；
     * - 展开卡片直接提供「标记已取」与「打开首页/全部」按钮，并配置 reopen="close" 防止点完消岛。
     */
    fun attachPickupHyperFocusExtras(
        context: Context,
        primaryCode: String,
        primaryStation: String,
        unpickedCount: Int,
        title: String,
        body: String,
        enableFloat: Boolean,
        markPickedPi: PendingIntent,
        openHomePi: PendingIntent,
        targetExtras: Bundle
    ) {
        val protocolVersion = if (isSupportSuperIsland(context)) 3 else 1
        val focusJson = buildPickupFocusParamJson(
            primaryCode = primaryCode,
            primaryStation = primaryStation,
            unpickedCount = unpickedCount,
            title = title,
            body = body,
            enableFloat = enableFloat,
            protocolVersion = protocolVersion
        )

        val appIcon = createRoundedAppIcon(context)
        val notifIcon = createActionBitmapIcon(context)

        val picsBundle = Bundle().apply {
            putParcelable(PIC_APP_KEY, appIcon)
        }
        val actionsBundle = Bundle().apply {
            putParcelable(
                ACTION_PICKUP_DONE_KEY,
                Notification.Action.Builder(notifIcon, "标记已取", markPickedPi).build()
            )
            putParcelable(
                ACTION_PICKUP_OPEN_KEY,
                Notification.Action.Builder(notifIcon, "查看全部", openHomePi).build()
            )
        }

        targetExtras.putBundle("miui.focus.pics", picsBundle)
        targetExtras.putBundle("miui.focus.actions", actionsBundle)
        targetExtras.putString("miui.focus.param", focusJson)
        targetExtras.putString("miui.focus.ticker", "取件码 $primaryCode")
        targetExtras.putBoolean("miui.island.updateNoFloat", !enableFloat)
        targetExtras.putBoolean("miui.island.firstFloat", enableFloat)
        targetExtras.putBoolean("miui.enableFloat", enableFloat)
    }

    internal fun buildPickupFocusParamJson(
        primaryCode: String,
        primaryStation: String,
        unpickedCount: Int,
        title: String,
        body: String,
        enableFloat: Boolean = false,
        protocolVersion: Int = 3
    ): String {
        val accentLight = "#EA580C"
        val accentDark = "#FB923C"
        val shortStation = primaryStation.ifBlank { "快递驿站" }.take(8)
        val shortCode = primaryCode.trim().take(12)
        val count = unpickedCount.coerceAtLeast(1)

        val baseInfo = JSONObject().apply {
            put("type", 1)
            put("title", title)
            put("subTitle", if (count > 1) "${count}件待取" else "待取快递")
            put("content", body.replace("\n", " · ").take(96))
            put("colorTitle", accentLight)
            put("colorTitleDark", accentDark)
            put("showDivider", true)
        }

        val textButtons = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", "标记已取")
                    put("actionBgColor", "#16A34A")
                    put("actionBgColorDark", "#15803D")
                    put("actionTitleColor", "#FFFFFF")
                    put("actionTitleColorDark", "#FFFFFF")
                    put("actionIntentType", 2)
                    put("actionIntent", ACTION_PICKUP_DONE_KEY)
                    put("action", ACTION_PICKUP_DONE_KEY)
                }
            )
            put(
                JSONObject().apply {
                    put("type", 1)
                    put("actionTitle", if (count > 1) "全部(${count}件)" else "打开首页")
                    put("actionBgColor", "#EA580C")
                    put("actionBgColorDark", "#C2410C")
                    put("actionTitleColor", "#FFFFFF")
                    put("actionTitleColorDark", "#FFFFFF")
                    put("actionIntentType", 1)
                    put("actionIntent", ACTION_PICKUP_OPEN_KEY)
                    put("action", ACTION_PICKUP_OPEN_KEY)
                }
            )
        }

        val bigIslandArea = JSONObject().apply {
            put(
                "imageTextInfoLeft",
                JSONObject().apply {
                    put("type", 1)
                    put(
                        "picInfo",
                        JSONObject().apply {
                            put("type", 1)
                            put("pic", PIC_APP_KEY)
                        }
                    )
                    put(
                        "textInfo",
                        JSONObject().apply {
                            put("title", shortStation)
                            put("content", if (count > 1) "${count}件待取" else "待取快递")
                        }
                    )
                }
            )
            // 采用官方 V3 LEFT_TEXT 模板：右侧直接使用 bigIslandArea.textInfo 展示高亮取件码
            put(
                "textInfo",
                JSONObject().apply {
                    put("title", shortCode)
                    put("content", if (count > 1) "+${count - 1}件" else "未取")
                    put("showHighlightColor", true)
                }
            )
        }

        val smallIslandArea = JSONObject().apply {
            put(
                "picInfo",
                JSONObject().apply {
                    put("type", 1)
                    put("pic", PIC_APP_KEY)
                }
            )
        }

        // HyperOS 规范：param_v2.timeout 单位为分钟（720 = 12小时上限），param_island.islandTimeout 单位为秒（43200 = 12小时）
        val persistentIslandSec = 12 * 3600
        val persistentCardMin = 12 * 60
        val paramIsland = JSONObject().apply {
            put("islandProperty", 1)
            put("islandPriority", 2)
            put("islandOrder", false)
            put("islandTimeout", persistentIslandSec)
            put("dismissIsland", false)
            put("needCloseAnimation", true)
            put("highlightColor", accentLight)
            put("bigIslandArea", bigIslandArea)
            put("smallIslandArea", smallIslandArea)
        }

        val paramV2 = JSONObject().apply {
            put("protocol", protocolVersion)
            put("business", "autoledger_pickup")
            put("updatable", true)
            put("reopen", "close")
            put("ticker", "取件码 $shortCode")
            put("tickerPic", PIC_APP_KEY)
            put("enableFloat", enableFloat)
            put("isShowNotification", true)
            put("islandFirstFloat", enableFloat)
            put("timeout", persistentCardMin)
            put("aodTitle", "待取 $shortCode")
            put("aodPic", PIC_APP_KEY)
            put("picInfo", JSONObject().apply { put("type", 1); put("pic", PIC_APP_KEY) })
            put("baseInfo", baseInfo)
            put("textButton", textButtons)
            put("param_island", paramIsland)
        }

        return JSONObject().apply {
            put("param_v2", paramV2)
            put("isShowNotification", true)
        }.toString()
    }
}
