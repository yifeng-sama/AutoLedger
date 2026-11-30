package com.autoledger.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.BackendClient
import com.autoledger.data.OtpPlainPayload
import com.autoledger.data.OtpStatusData
import com.autoledger.data.Prefs
import com.autoledger.data.SmsOtpCrypto
import com.autoledger.service.OtpArrivalWatcher
import com.autoledger.service.SmsInboxObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OtpRelaySettingsCard(
    prefs: Prefs,
    otpStatus: OtpStatusData,
    onOpenVault: () -> Unit,
    onRefreshStatus: () -> Unit
) {
    val sem = LocalLedgerColors.current
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = sem.cardBg)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("加密短信验证码中继", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = sem.textPrimary)
            OtpRelaySettingsContent(
                prefs = prefs,
                otpStatus = otpStatus,
                onOpenVault = onOpenVault,
                onRefreshStatus = onRefreshStatus
            )
        }
    }
}

@Composable
fun OtpRelaySettingsContent(
    prefs: Prefs,
    otpStatus: OtpStatusData,
    onOpenVault: () -> Unit,
    onRefreshStatus: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var senderEnabled by remember { mutableStateOf(prefs.otpSenderEnabled) }
    var forwardAllSms by remember { mutableStateOf(prefs.otpForwardAllSms) }
    var receiverNotify by remember { mutableStateOf(prefs.otpReceiverNotifyEnabled) }
    var burnAfterRead by remember { mutableStateOf(prefs.otpBurnAfterRead) }
    var extraPass by remember { mutableStateOf(prefs.otpExtraPassphrase) }
    var showExtraPass by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf("") }
    var hasReadSms by remember { mutableStateOf(SmsInboxObserver.hasReadSmsPermission(context)) }
    var hasRecvSms by remember { mutableStateOf(SmsInboxObserver.hasReceiveSmsPermission(context)) }
    var inboxRunning by remember { mutableStateOf(SmsInboxObserver.isRunning()) }

    val smsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasReadSms = SmsInboxObserver.hasReadSmsPermission(context)
        hasRecvSms = SmsInboxObserver.hasReceiveSmsPermission(context)
        if (hasReadSms) {
            inboxRunning = SmsInboxObserver.ensureRegistered(context)
        }
        testMsg = if (hasReadSms && hasRecvSms) {
            "短信权限已全部授权，三通道监听（广播 + 短信箱 + 通知）已就绪。"
        } else {
            "短信权限仍未完全放行：Android 13~15 请点下方「打开应用信息」→ 右上角 ⋮「允许受限制的设置」→ 权限 → 开启短信。"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OtpSwitchLine("本机作为发件机（自动加密上传）", senderEnabled) {
                senderEnabled = it
                prefs.otpSenderEnabled = it
                if (it) {
                    hasReadSms = SmsInboxObserver.hasReadSmsPermission(context)
                    hasRecvSms = SmsInboxObserver.hasReceiveSmsPermission(context)
                    if (hasReadSms) {
                        inboxRunning = SmsInboxObserver.ensureRegistered(context)
                    } else {
                        smsPermLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                        )
                    }
                }
                Toast.makeText(
                    context,
                    if (it) "已开启发件机模式（广播 + 短信箱双保险捕获）" else "已关闭本机自动加密上传",
                    Toast.LENGTH_SHORT
                ).show()
            }
            if (senderEnabled) {
                OtpSwitchLine("转发收件箱全部短信（不限关键词）", forwardAllSms) {
                    forwardAllSms = it
                    prefs.otpForwardAllSms = it
                }
                val permOk = hasReadSms && hasRecvSms
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.cardBg)
                        .border(0.75.dp, sem.border, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = buildString {
                            append("诊断：")
                            append("读短信=${if (hasReadSms) "正常" else "缺失"} · ")
                            append("收广播=${if (hasRecvSms) "正常" else "缺失"} · ")
                            append("短信箱=${if (inboxRunning) "运行中" else "未启动"}")
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (permOk && inboxRunning) sem.successText else sem.dangerText
                    )
                    if (!permOk) {
                        Text(
                            "Android 14/15 需授予「短信权限」才能通过广播+短信箱捕获；若弹窗被拦截请点下方应用信息放行受限制设置。",
                            fontSize = 10.sp,
                            color = sem.textMuted,
                            lineHeight = 14.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    smsPermLauncher.launch(
                                        arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                            ) { Text("申请短信权限", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:${context.packageName}")
                                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                            ) { Text("打开应用信息", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        }
                    }
                }
            }
            OtpSwitchLine("收到验证码时弹系统通知", receiverNotify) {
                receiverNotify = it
                prefs.otpReceiverNotifyEnabled = it
                OtpArrivalWatcher.restart(context)
                onRefreshStatus()
            }
            OtpSwitchLine("拉取后销毁云端密文（阅后即焚）", burnAfterRead) {
                burnAfterRead = it
                prefs.otpBurnAfterRead = it
            }

            OutlinedTextField(
                value = extraPass,
                onValueChange = {
                    extraPass = it
                    prefs.otpExtraPassphrase = it
                },
                label = { Text("额外本地加盐口令（选填，留空复用现密钥）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                visualTransformation = if (showExtraPass) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showExtraPass = !showExtraPass }) {
                        Text(if (showExtraPass) "隐藏" else "显示", fontSize = 11.sp, maxLines = 1, softWrap = false)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenVault,
                    modifier = Modifier.weight(1.1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    val label = if (otpStatus.count > 0) "拉取解密 (${otpStatus.count})" else "打开收件箱"
                    Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = {
                        val baseSec = prefs.otpBaseSecret()
                        if (baseSec.isBlank()) {
                            testMsg = "请先在上方填写传输加密密钥或 API_TOKEN"
                            return@OutlinedButton
                        }
                        testMsg = "正在本地加密并上传测试密文..."
                        scope.launch(Dispatchers.IO) {
                            val code = (100000..999999).random().toString()
                            val payload = OtpPlainPayload(
                                code = code,
                                appName = "加密测试",
                                sender = "10690000",
                                body = "【AutoLedger测试】您的本地加密验证码为 $code，5分钟内有效。",
                                receivedAt = System.currentTimeMillis()
                            )
                            val blob = SmsOtpCrypto.encryptOtp(
                                baseSecret = baseSec,
                                extraPassphrase = prefs.otpExtraPassphrase,
                                payload = payload,
                                sourceDevice = "${prefs.deviceName}(测试)"
                            )
                            val (ok, detail) = BackendClient(prefs).pushEncryptedOtp(blob, ttlSeconds = 300)
                            withContext(Dispatchers.Main) {
                                testMsg = if (ok) {
                                    "已加密上传 1 条测试密文，稍候将弹出通知。"
                                } else {
                                    "上传失败：$detail"
                                }
                                if (ok) onRefreshStatus()
                            }
                        }
                    },
                    modifier = Modifier.weight(0.9f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("发测试密文", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }

            if (senderEnabled) {
                OutlinedButton(
                    onClick = {
                        testMsg = "正在读取收件箱最新 1 条短信并实测加密上传..."
                        scope.launch(Dispatchers.IO) {
                            val (ok, msg) = SmsInboxObserver.scanLatestInboxSmsAndPush(context)
                            withContext(Dispatchers.Main) {
                                hasReadSms = SmsInboxObserver.hasReadSmsPermission(context)
                                hasRecvSms = SmsInboxObserver.hasReceiveSmsPermission(context)
                                inboxRunning = SmsInboxObserver.isRunning()
                                testMsg = msg
                                if (ok) onRefreshStatus()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("实测读取最近 1 条真实短信并上传", fontSize = 11.sp, maxLines = 1, softWrap = false)
                }
            }

            if (testMsg.isNotBlank()) {
                Text(testMsg, fontSize = 11.sp, color = sem.textSecondary)
            }
    }
}

@Composable
fun OtpVaultDialog(
    prefs: Prefs,
    initialStatus: OtpStatusData,
    onDismiss: () -> Unit,
    onStatusChanged: (OtpStatusData) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var status by remember { mutableStateOf(initialStatus) }
    var burnAfterRead by remember { mutableStateOf(prefs.otpBurnAfterRead) }
    var busy by remember { mutableStateOf(false) }
    var decrypted by remember { mutableStateOf<OtpPlainPayload?>(null) }
    var decryptedFromDevice by remember { mutableStateOf("") }
    var decryptedBurned by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }

    fun refreshNow() {
        busy = true
        scope.launch(Dispatchers.IO) {
            val (st, err) = BackendClient(prefs).fetchOtpStatus()
            withContext(Dispatchers.Main) {
                busy = false
                if (st != null) {
                    status = st
                    onStatusChanged(st)
                    if (st.count == 0 && decrypted == null) {
                        feedback = "当前云端暂无待拉取的加密验证码"
                    }
                } else if (!err.isNullOrBlank()) {
                    feedback = "⚠️ 刷新失败：$err"
                }
            }
        }
    }

    fun pullAndDecrypt(otpId: String?) {
        val baseSec = prefs.otpBaseSecret()
        if (baseSec.isBlank()) {
            feedback = "⚠️ 本机尚未配置基础密钥（TRANSPORT_SECRET / API_TOKEN）"
            return
        }
        busy = true
        feedback = "正在拉取密文并在本机用 ChaCha20-Poly1305 解密..."
        scope.launch(Dispatchers.IO) {
            val client = BackendClient(prefs)
            val (blob, err) = client.pullEncryptedOtp(otpId = otpId, burnAfterRead = burnAfterRead)
            if (blob == null) {
                withContext(Dispatchers.Main) {
                    busy = false
                    feedback = "⚠️ ${err ?: "拉取失败"}"
                }
                return@launch
            }
            val decResult = try {
                SmsOtpCrypto.decryptOtp(baseSec, prefs.otpExtraPassphrase, blob) to null
            } catch (e: Exception) {
                null to "本地解密失败：请确认两台手机的传输密钥及额外口令完全一致"
            }
            val (freshStatus, _) = client.fetchOtpStatus()
            withContext(Dispatchers.Main) {
                busy = false
                if (freshStatus != null) {
                    status = freshStatus
                    onStatusChanged(freshStatus)
                }
                if (decResult.first != null) {
                    decrypted = decResult.first
                    decryptedFromDevice = blob.sourceDevice
                    decryptedBurned = blob.burned
                    feedback = if (blob.burned) "✅ 已在本机解密，云端密文已同步阅后即焚" else "✅ 已在本机解密（云端密文仍保留至到期）"
                } else {
                    feedback = "⚠️ ${decResult.second}"
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshNow()
    }

    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.CHINA) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("加密验证码收件箱", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                TextButton(
                    enabled = !busy,
                    onClick = { refreshNow() },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) { Text("刷新", fontSize = 12.sp, maxLines = 1, softWrap = false) }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 解密后的验证码展示卡片（仅存在于本机内存，关闭弹窗即清）
                decrypted?.let { plain ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(sem.selectedBg)
                            .border(1.5.dp, sem.accent, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${plain.appName} · 来自 $decryptedFromDevice",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = sem.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = if (decryptedBurned) "已阅后即焚" else "本机已解密",
                                fontSize = 10.sp,
                                color = sem.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Text(
                            text = plain.code.ifBlank { "未提取到纯数字码" },
                            fontSize = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 3.sp,
                            color = sem.textPrimary
                        )
                        if (plain.body.isNotBlank()) {
                            Text(
                                text = plain.body,
                                fontSize = 11.sp,
                                color = sem.textSecondary,
                                lineHeight = 16.sp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("otp_code", plain.code))
                                    Toast.makeText(context, "已复制验证码：${plain.code}", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) { Text("复制验证码", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                            OutlinedButton(
                                onClick = { decrypted = null },
                                modifier = Modifier.weight(0.7f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) { Text("隐藏", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                        }
                    }
                }

                // 云端到达信号列表（未点击拉取前绝不拉取/解密）
                if (status.items.isNotEmpty()) {
                    Text(
                        "云端待拉取密文（${status.count} 条，点击后才在本机解密）：",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = sem.textPrimary
                    )
                    status.items.take(4).forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(sem.subCardBg)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "来自 ${item.sourceDevice} · ${timeFmt.format(Date(item.createdAt))}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = sem.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "ChaCha20 密文 · 剩余 ${item.remainingSeconds} 秒自动销毁",
                                    fontSize = 10.sp,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = { pullAndDecrypt(item.id) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) { Text("拉取解密", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                        }
                    }
                } else if (decrypted == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.subCardBg)
                            .padding(14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "暂无到达的加密验证码\n发件机收到验证码短信后会在此提醒",
                            fontSize = 12.sp,
                            color = sem.textMuted,
                            lineHeight = 18.sp
                        )
                    }
                }

                HorizontalDivider(color = sem.border)

                OtpSwitchLine("拉取解密后立即销毁云端密文", burnAfterRead) {
                    burnAfterRead = it
                    prefs.otpBurnAfterRead = it
                }

                if (feedback.isNotBlank()) {
                    Text(feedback, fontSize = 11.sp, color = sem.textSecondary, lineHeight = 15.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && status.count > 0,
                onClick = { pullAndDecrypt(null) }
            ) {
                Text(if (busy) "处理中..." else "拉取最新并解密", fontSize = 12.sp, maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (status.count > 0) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch(Dispatchers.IO) {
                                BackendClient(prefs).clearServerOtps()
                                val (st, _) = BackendClient(prefs).fetchOtpStatus()
                                withContext(Dispatchers.Main) {
                                    busy = false
                                    if (st != null) {
                                        status = st
                                        onStatusChanged(st)
                                    }
                                    feedback = "已立即粉碎云端全部待取密文"
                                }
                            }
                        }
                    ) { Text("清空云端", fontSize = 12.sp, color = sem.dangerText, maxLines = 1, softWrap = false) }
                }
                TextButton(enabled = !busy, onClick = onDismiss) {
                    Text("关闭", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }
        }
    )
}

@Composable
private fun OtpSwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = sem.textPrimary,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
