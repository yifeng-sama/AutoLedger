package com.autoledger.service

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.autoledger.data.CaptureDebugLog
import java.io.BufferedReader
import java.io.InputStreamReader

object RootKeepAliveHelper {

    fun isAccessibilityEnabledInSystem(context: Context): Boolean {
        val target = ComponentName(context, PaymentAccessibilityService::class.java).flattenToString()
        val shortTarget = "${context.packageName}/${PaymentAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(target, ignoreCase = true) || it.equals(shortTarget, ignoreCase = true) }
    }

    fun isRootAvailable(): Boolean {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val out = BufferedReader(InputStreamReader(p.inputStream)).readText()
            p.waitFor()
            out.contains("uid=0")
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 专供已 Root 设备：
     * 彻底解决澎湃 OS 杀掉无障碍进程但保留设置项导致的“假活”问题：
     * 若检测到服务未真正在跑（!isRunning），先从 enabled_accessibility_services 移除再重新写回，
     * 强制 Android 系统立刻重新 bind 拉起 PaymentAccessibilityService！
     */
    fun ensureAccessibilityEnabledIfRooted(context: Context, forceRebind: Boolean = false): Pair<Boolean, String> {
        if (!forceRebind && PaymentAccessibilityService.isRunning) {
            return true to "无障碍服务正在正常运行中"
        }

        val serviceId = "${context.packageName}/${PaymentAccessibilityService::class.java.name}"
        return try {
            val current = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()

            val safeComponentRegex = Regex("^[A-Za-z0-9._/:$-]+$")
            val otherServices = current.split(':')
                .map { it.trim() }
                .filter {
                    it.isNotEmpty() &&
                        !it.equals(serviceId, ignoreCase = true) &&
                        safeComponentRegex.matches(it) &&
                        !it.contains('$')
                }

            val withoutUs = otherServices.joinToString(":")
            val withUs = (otherServices + serviceId).joinToString(":")
            val safePkg = context.packageName.replace(Regex("[^A-Za-z0-9._]"), "")

            // 先移除再写回（严格使用单引号 + 白名单字符过滤，彻底杜绝 Root Shell 注入风险）
            val cmd = buildString {
                if (current.contains(serviceId, ignoreCase = true)) {
                    append("settings put secure enabled_accessibility_services '$withoutUs' && ")
                    append("sleep 0.4 && ")
                }
                append("settings put secure enabled_accessibility_services '$withUs' && ")
                append("settings put secure accessibility_enabled 1 && ")
                append("dumpsys deviceidle whitelist +'$safePkg'")
            }
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val code = proc.waitFor()
            if (code == 0) {
                CaptureDebugLog.add("Root保活", "已强制重新拉起无障碍服务并加入电池白名单")
                true to "Root 拉活成功：已重新绑定无障碍服务并加入电池白名单"
            } else {
                CaptureDebugLog.add("Root保活", "su 返回码 $code")
                false to "su 命令返回码 $code，请在 Magisk/KernelSU 中授予本应用 Root 权限"
            }
        } catch (e: Exception) {
            CaptureDebugLog.add("Root保活", "执行失败：${e.message}")
            false to "未检测到 Root 或授权被拒绝：${e.message}"
        }
    }
}
