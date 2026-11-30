package com.autoledger.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.Prefs
import com.autoledger.parser.PaymentScreenParser
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

class PaymentAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var trailingScanRunnable: Runnable? = null
    private var lastActivityClassName: String? = null
    private var lastScanTime: Long = 0L
    private var lastOcrTime: Long = 0L
    private var lastDiagLogTime: Long = 0L
    private var lastMatchedScreenHash: Int = 0
    private val recentFingerprints = LinkedHashMap<String, Long>()
    private val ocrInFlight = AtomicBoolean(false)

    private val textRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
        CaptureDebugLog.add("无障碍", "无障碍服务已连接并开始工作")
        OtpArrivalWatcher.ensureRunning(this)
        SmsInboxObserver.ensureRegistered(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        trailingScanRunnable?.let { handler.removeCallbacks(it) }
        CaptureDebugLog.add("无障碍", "无障碍服务已停止")
        try {
            textRecognizer.close()
        } catch (_: Exception) {
        }
    }

    override fun onInterrupt() {
        // no-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        val prefs = Prefs(this)

        val interested = when (pkg) {
            PaymentScreenParser.PKG_WECHAT -> prefs.watchWechat
            PaymentScreenParser.PKG_ALIPAY -> prefs.watchAlipay
            else -> false
        }
        if (!interested) return

        // 仅记录真正的 Activity/页面类名，防止被 FrameLayout / Dialog / Toast 覆盖掉真实页面名！
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val rawCls = event.className?.toString().orEmpty()
            if (isMeaningfulPageClass(rawCls)) {
                lastActivityClassName = rawCls
                lastMatchedScreenHash = 0
            }
            // 窗口切换时快速扫描一次（200ms），不让后续 content_changed 饥饿推迟！
            trailingScanRunnable?.let { handler.removeCallbacks(it) }
            val fastRun = Runnable { inspectCurrentWindows(pkg, lastActivityClassName) }
            trailingScanRunnable = fastRun
            handler.postDelayed(fastRun, 200L)
            return
        }

        // 内容更新事件：采用「前沿限流 + 尾沿补扫」，彻底解决微信支付动画不断刷事件导致 420ms 防抖永远触发不了的问题！
        val now = System.currentTimeMillis()
        if (now - lastScanTime >= 380L) {
            lastScanTime = now
            inspectCurrentWindows(pkg, lastActivityClassName)
        }
        trailingScanRunnable?.let { handler.removeCallbacks(it) }
        val trailRun = Runnable {
            lastScanTime = System.currentTimeMillis()
            inspectCurrentWindows(pkg, lastActivityClassName)
        }
        trailingScanRunnable = trailRun
        handler.postDelayed(trailRun, 360L)
    }

    private fun isMeaningfulPageClass(cls: String): Boolean {
        if (cls.isBlank()) return false
        if (cls.startsWith("android.widget.") || cls.startsWith("android.view.")) return false
        if (cls.startsWith("androidx.recyclerview") || cls.startsWith("androidx.viewpager")) return false
        if (cls.endsWith("PopupWindow") || cls.endsWith("Toast")) return false
        return true
    }

    private fun inspectCurrentWindows(pkg: String, activityClass: String?) {
        val appLabel = if (pkg == PaymentScreenParser.PKG_ALIPAY) "支付宝" else "微信"
        val shortClass = activityClass?.substringAfterLast('.') ?: "Unknown"

        // 若当前明确处于微信主页(LauncherUI)或聊天详情页(ChattingUI)等屏蔽页面，直接跳过，既省电又零误报！
        if (PaymentScreenParser.isBlockedHomeOrChatActivity(pkg, activityClass)) {
            return
        }

        // 关键修复：按窗口层级从顶层到底层【逐个窗口独立解析】，绝不把后台聊天窗口的“按住说话”混进顶层支付浮窗里！
        val perWindowLines = mutableListOf<List<String>>()
        try {
            val matchedWindows = windows
                ?.filter { w ->
                    val r = w.root
                    val samePkg = r?.packageName?.toString() == pkg
                    if (!samePkg) r?.recycle()
                    samePkg
                }
                ?.sortedWith(compareByDescending<android.view.accessibility.AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer })
                .orEmpty()

            for (w in matchedWindows) {
                val r = w.root ?: continue
                val wLines = mutableListOf<String>()
                try {
                    collectVisibleText(r, wLines, depth = 0)
                } finally {
                    try {
                        r.recycle()
                    } catch (_: Exception) {
                    }
                }
                if (wLines.isNotEmpty()) {
                    perWindowLines.add(wLines)
                }
            }
        } catch (_: Exception) {
        }

        // 兜底补充 rootInActiveWindow
        if (perWindowLines.isEmpty()) {
            val root = rootInActiveWindow
            if (root != null) {
                val rLines = mutableListOf<String>()
                try {
                    if (root.packageName?.toString() == pkg) {
                        collectVisibleText(root, rLines, depth = 0)
                    }
                } finally {
                    try {
                        root.recycle()
                    } catch (_: Exception) {
                    }
                }
                if (rLines.isNotEmpty()) perWindowLines.add(rLines)
            }
        }

        // 策略 1：优先逐个窗口独立尝试节点树解析（顶层支付浮窗优先命中，彻底避免被底层聊天页污染！）
        var firstDiagReason = "空窗口"
        var primaryLines: List<String> = emptyList()
        for (wLines in perWindowLines) {
            if (primaryLines.isEmpty()) primaryLines = wLines
            val diag = PaymentScreenParser.parseScreenWithDiagnostic(pkg, wLines, activityClass)
            if (diag.payment != null) {
                val p = diag.payment
                val screenHash = wLines.take(10).joinToString("|").hashCode()
                if (screenHash == lastMatchedScreenHash) return
                lastMatchedScreenHash = screenHash
                CaptureDebugLog.add("无障碍", "$appLabel($shortClass) 节点捕获成功：¥${String.format("%.2f", p.amountCents / 100.0)} ${p.merchant}")
                dispatchIfFresh(p.channel, p.amountCents, p.merchant) {
                    CapturePipeline.handleCapturedPayment(this, p)
                }
                return
            }
            if (firstDiagReason == "空窗口") firstDiagReason = diag.reason
        }

        // 策略 2：判断是否处于真实支付结果页但节点未暴露金额（如微信 Kinda UIPageFragmentActivity / WalletOrderInfoNewUI / 支付宝 MspContainerActivity）
        val now = System.currentTimeMillis()
        val looksPay = PaymentScreenParser.looksLikePaymentPageMissingAmount(pkg, primaryLines, activityClass)
        if (looksPay && now - lastDiagLogTime >= 2_000L) {
            lastDiagLogTime = now
            val preview = primaryLines.take(6).joinToString(" | ").take(90)
            CaptureDebugLog.add("无障碍", "$appLabel($shortClass) 疑似支付页(${firstDiagReason})，行=${primaryLines.size} [$preview]")
        }

        val prefs = Prefs(this)
        if (prefs.enableOcrFallback && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && looksPay) {
            if (now - lastOcrTime >= 1_800L && ocrInFlight.compareAndSet(false, true)) {
                lastOcrTime = now
                CaptureDebugLog.add("OCR", "触发 $appLabel($shortClass) 静默离线 OCR 识别...")
                runSilentOcrFallback(pkg, appLabel, activityClass)
            }
        }
    }

    private fun runSilentOcrFallback(pkg: String, appLabel: String, activityClass: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            ocrInFlight.set(false)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        var softwareBitmap: Bitmap? = null
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            softwareBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap?.recycle()
                        } catch (_: Exception) {
                            softwareBitmap = null
                        } finally {
                            try {
                                buffer.close()
                            } catch (_: Exception) {
                            }
                        }

                        val bmp = softwareBitmap
                        if (bmp == null) {
                            CaptureDebugLog.add("OCR", "$appLabel 截屏转换 Bitmap 失败")
                            ocrInFlight.set(false)
                            return
                        }

                        val inputImage = InputImage.fromBitmap(bmp, 0)
                        textRecognizer.process(inputImage)
                            .addOnSuccessListener { visionText ->
                                val ocrLines = visionText.textBlocks
                                    .flatMap { it.lines }
                                    .map { it.text.trim() }
                                    .filter { it.isNotEmpty() }
                                val ocrDiag = PaymentScreenParser.parseScreenWithDiagnostic(pkg, ocrLines, activityClass)
                                if (ocrDiag.payment != null) {
                                    val p = ocrDiag.payment
                                    CaptureDebugLog.add("OCR", "$appLabel 离线识别成功：¥${String.format("%.2f", p.amountCents / 100.0)} ${p.merchant}")
                                    dispatchIfFresh(p.channel, p.amountCents, p.merchant) {
                                        CapturePipeline.handleCapturedPayment(this@PaymentAccessibilityService, p)
                                    }
                                } else {
                                    val preview = ocrLines.take(6).joinToString(" | ").take(90)
                                    CaptureDebugLog.add("OCR", "$appLabel 识别未命中(${ocrDiag.reason})，行=${ocrLines.size} [$preview]")
                                }
                            }
                            .addOnFailureListener { e ->
                                CaptureDebugLog.add("OCR", "$appLabel 识别异常：${e.message}")
                            }
                            .addOnCompleteListener {
                                try {
                                    bmp.recycle()
                                } catch (_: Exception) {
                                }
                                ocrInFlight.set(false)
                            }
                    }

                    override fun onFailure(errorCode: Int) {
                        CaptureDebugLog.add("OCR", "$appLabel takeScreenshot 失败(code=$errorCode)")
                        ocrInFlight.set(false)
                    }
                }
            )
        } catch (e: Exception) {
            CaptureDebugLog.add("OCR", "$appLabel 截屏异常：${e.message}")
            ocrInFlight.set(false)
        }
    }

    private fun dispatchIfFresh(channel: String, amountCents: Long, merchant: String, action: () -> Unit) {
        val fp = "$channel|$amountCents|${merchant.trim()}"
        val now = System.currentTimeMillis()
        // 清理 90 秒前的旧指纹；90 秒内同一笔金额+商户绝不重复弹出/重复提交
        val it = recentFingerprints.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value > 90_000L) it.remove()
        }
        val prevTime = recentFingerprints[fp]
        if (prevTime != null && now - prevTime < 90_000L) {
            CaptureDebugLog.add("防重", "90秒内重复指纹已拦截：$fp")
            return
        }
        recentFingerprints[fp] = now
        action()
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 28 || out.size > 160) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty() && txt.length <= 120) {
            out.add(txt)
        } else {
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc.length <= 120 && desc != txt) {
                out.add(desc)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) {
                try {
                    collectVisibleText(child, out, depth + 1)
                } finally {
                    try {
                        child.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false
    }
}
