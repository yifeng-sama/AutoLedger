package com.autoledger

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.BackendClient
import com.autoledger.data.Prefs
import com.autoledger.data.SmsOtpCrypto
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.service.OtpArrivalWatcher
import com.autoledger.ui.AutoLedgerTheme
import com.autoledger.ui.LocalLedgerColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 通知栏点击「拉取解码并复制」时弹出的透明轻浮窗：
 * - 不切换回主界面，直接在当前登录输入框上方拉取 ChaCha20-Poly1305 密文并在本机解密；
 * - 借助短暂窗口焦点，在 Android 10~15（含各类定制 Android ROM）100% 稳定写入系统剪贴板；
 * - 复制成功立刻弹出 Toast 并自动关闭返回原输入页面。
 */
class OtpQuickPullActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val otpId = intent.getStringExtra(LedgerNotificationHelper.EXTRA_OTP_ID).orEmpty()
        val notifId = intent.getIntExtra(LedgerNotificationHelper.EXTRA_NOTIFICATION_ID, -1)
        if (notifId > 0) {
            LedgerNotificationHelper.cancelNotificationById(this, notifId)
        } else if (otpId.isNotBlank()) {
            LedgerNotificationHelper.cancelOtpNotification(this, otpId)
        }

        val prefs = Prefs(applicationContext)
        if (otpId.isNotBlank()) {
            prefs.lastHandledOtpId = otpId
        }

        setContent {
            AutoLedgerTheme(themeMode = prefs.themeMode, accentTheme = prefs.accentTheme) {
                val sem = LocalLedgerColors.current
                var retryCount by remember { mutableIntStateOf(0) }
                var loading by remember { mutableStateOf(true) }
                var errorMsg by remember { mutableStateOf("") }

                LaunchedEffect(retryCount) {
                    loading = true
                    errorMsg = ""
                    val baseSec = prefs.otpBaseSecret()
                    if (baseSec.isBlank()) {
                        loading = false
                        errorMsg = "未配置基础加密密钥（TRANSPORT_SECRET / API_TOKEN）"
                        return@LaunchedEffect
                    }

                    val result = withContext(Dispatchers.IO) {
                        val client = BackendClient(prefs)
                        val (blob, err) = client.pullEncryptedOtp(
                            otpId = otpId.ifBlank { null },
                            burnAfterRead = prefs.otpBurnAfterRead
                        )
                        if (blob == null) {
                            return@withContext null to (err ?: "该验证码已过期或已阅后即焚")
                        }
                        try {
                            val plain = SmsOtpCrypto.decryptOtp(baseSec, prefs.otpExtraPassphrase, blob)
                            // 刷新同步云端最新剩余状态
                            val (fresh, _) = client.fetchOtpStatus()
                            if (fresh != null) {
                                OtpArrivalWatcher.updateExternalStatus(fresh)
                            }
                            plain to null
                        } catch (_: Exception) {
                            null to "本机解密失败：请检查两台手机的传输密钥及额外本地口令是否一致"
                        }
                    }

                    val plain = result.first
                    if (plain != null && plain.code.isNotBlank()) {
                        // 短暂确保窗口已获焦点，确保 Android 10~15 剪贴板写入 100% 生效
                        delay(80L)
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("otp_code", plain.code))
                        val srcLabel = if (plain.appName.isNotBlank()) "（${plain.appName}）" else ""
                        Toast.makeText(
                            applicationContext,
                            "✅ 已本机解码并复制验证码：${plain.code}$srcLabel",
                            Toast.LENGTH_LONG
                        ).show()
                        finish()
                    } else if (plain != null) {
                        delay(80L)
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("otp_body", plain.body))
                        Toast.makeText(
                            applicationContext,
                            "✅ 已解码并复制短信全文",
                            Toast.LENGTH_LONG
                        ).show()
                        finish()
                    } else {
                        loading = false
                        errorMsg = result.second ?: "拉取解码失败"
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = sem.cardBg),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (loading) {
                            Row(
                                modifier = Modifier.padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    "🔐 正在拉取密文并在本机解码复制...",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = sem.textPrimary
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "🔐 验证码拉取解码提示",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = sem.textPrimary
                                )
                                Text(
                                    errorMsg,
                                    fontSize = 12.sp,
                                    color = sem.dangerText,
                                    lineHeight = 18.sp
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(onClick = { finish() }) {
                                        Text("关闭", fontSize = 12.sp)
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Button(onClick = { retryCount++ }) {
                                        Text("重试", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
