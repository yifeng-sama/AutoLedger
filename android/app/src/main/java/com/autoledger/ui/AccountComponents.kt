package com.autoledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.AuthLoginResult
import com.autoledger.data.AuthMeData
import com.autoledger.data.AuthSessionItem
import com.autoledger.data.BackendClient
import com.autoledger.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AccountCard(
    prefs: Prefs,
    authMe: AuthMeData?,
    currentDisplayName: String,
    currentUsername: String,
    isAdmin: Boolean,
    onSwitchAccountSuccess: (AuthLoginResult) -> Unit,
    onInviteCodeUpdated: () -> Unit
) {
    val sem = LocalLedgerColors.current
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = sem.cardBg)
    ) {
        Box(Modifier.padding(14.dp)) {
            AccountSettingsContent(
                prefs = prefs,
                authMe = authMe,
                currentDisplayName = currentDisplayName,
                currentUsername = currentUsername,
                isAdmin = isAdmin,
                onSwitchAccountSuccess = onSwitchAccountSuccess,
                onInviteCodeUpdated = onInviteCodeUpdated
            )
        }
    }
}

@Composable
fun AccountSettingsContent(
    prefs: Prefs,
    authMe: AuthMeData?,
    currentDisplayName: String,
    currentUsername: String,
    isAdmin: Boolean,
    onSwitchAccountSuccess: (AuthLoginResult) -> Unit,
    onInviteCodeUpdated: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var showAuthDialog by remember { mutableStateOf(false) }
    var showChangePwdDialog by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var showSessionsDialog by remember { mutableStateOf(false) }

    val avatarChar = currentDisplayName.trim().firstOrNull()?.toString() ?: "高"
    val authModeLabel = when {
        prefs.authToken.isNotBlank() -> "独立会话已登录 · 账本完全隔离"
        authMe?.authMode == "legacy_token" -> "已自动归属「$currentDisplayName」"
        else -> "当前账本归属：$currentDisplayName"
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(sem.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = avatarChar,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = currentDisplayName,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isAdmin) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(sem.selectedBg)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    "管理员",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = sem.accent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    Text(
                        text = "账号：$currentUsername · $authModeLabel",
                        fontSize = 11.sp,
                        color = sem.textMuted,
                        lineHeight = 14.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { showAuthDialog = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("切换 / 注册账号", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { showChangePwdDialog = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("修改密码", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }

            if (prefs.authToken.isNotBlank() || authMe != null) {
                OutlinedButton(
                    onClick = { showSessionsDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("已登录设备管理（查看 / 一键下线）", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }

            if (isAdmin && authMe != null) {
                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                val inviteCode = authMe.registrationInviteCode
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "注册邀请码",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = sem.textPrimary
                        )
                        Text(
                            text = if (inviteCode.isNotBlank()) inviteCode else "已清空（当前暂停新注册）",
                            fontSize = 11.sp,
                            color = if (inviteCode.isNotBlank()) sem.accent else sem.warnText,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (inviteCode.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("invite_code", inviteCode))
                                    Toast.makeText(context, "已复制邀请码：$inviteCode", Toast.LENGTH_SHORT).show()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) { Text("复制", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        }
                        TextButton(
                            onClick = { showInviteDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) { Text("修改", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                    }
                }

                if (authMe.users.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(sem.cardBg)
                            .border(0.75.dp, sem.border, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            "已创建独立账本（${authMe.users.size} 个账号）",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = sem.textMuted
                        )
                        authMe.users.forEach { u ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${u.displayName}${if (u.isAdmin) " (管理员)" else ""}",
                                    fontSize = 11.sp,
                                    color = sem.textPrimary,
                                    fontWeight = if (u.username == currentUsername) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${u.txCount} 笔 · ${u.subCount} 会员",
                                    style = TabularNumStyle,
                                    fontSize = 11.sp,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
    }

    if (showAuthDialog) {
        AccountAuthDialog(
            prefs = prefs,
            defaultUsername = currentUsername,
            onDismiss = { showAuthDialog = false },
            onSuccess = { result ->
                showAuthDialog = false
                onSwitchAccountSuccess(result)
            }
        )
    }

    if (showChangePwdDialog) {
        ChangePasswordDialog(
            prefs = prefs,
            username = currentUsername,
            onDismiss = { showChangePwdDialog = false }
        )
    }

    if (showInviteDialog) {
        EditInviteCodeDialog(
            currentCode = authMe?.registrationInviteCode.orEmpty(),
            onDismiss = { showInviteDialog = false },
            onSave = { newCode ->
                showInviteDialog = false
                scope.launch(Dispatchers.IO) {
                    val (ok, msg) = BackendClient(prefs).updateInviteCode(newCode)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        if (ok) onInviteCodeUpdated()
                    }
                }
            }
        )
    }

    if (showSessionsDialog) {
        ActiveSessionsDialog(
            prefs = prefs,
            onDismiss = { showSessionsDialog = false }
        )
    }
}

@Composable
private fun AccountAuthDialog(
    prefs: Prefs,
    defaultUsername: String,
    onDismiss: () -> Unit,
    onSuccess: (AuthLoginResult) -> Unit
) {
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var mode by remember { mutableIntStateOf(0) } // 0=登录, 1=邀请码注册
    var username by remember { mutableStateOf(defaultUsername) }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text(if (mode == 0) "账号登录 / 切换账本" else "邀请码注册新账本", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 双分段切换（登录 / 注册）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.subCardBg)
                        .border(1.dp, sem.border, RoundedCornerShape(10.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("账号登录", "邀请码注册").forEachIndexed { idx, label ->
                        val selected = mode == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) sem.accent else Color.Transparent)
                                .clickable {
                                    mode = idx
                                    errorMsg = ""
                                    if (idx == 1 && username == defaultUsername) {
                                        username = ""
                                    }
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) Color.White else sem.textSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it; errorMsg = "" },
                    label = { Text(if (mode == 0) "账号名称（默认管理员：admin）" else "新账号名称（至少2字）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (mode == 1) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("显示昵称（选填，默认同账号名）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; errorMsg = "" },
                    label = { Text(if (mode == 0) "密码（初始密码见服务端部署日志）" else "设置密码（至少6位）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(if (showPassword) "隐藏" else "显示", fontSize = 11.sp, maxLines = 1, softWrap = false)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (mode == 1) {
                    OutlinedTextField(
                        value = inviteCode,
                        onValueChange = { inviteCode = it; errorMsg = "" },
                        label = { Text("注册邀请码（向管理员获取）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (errorMsg.isNotBlank()) {
                    Text(errorMsg, fontSize = 12.sp, color = sem.dangerText)
                }

                Text(
                    text = if (mode == 0) {
                        "登录后，本机自动抓取与手动记账都将存入该账号的独立账本。"
                    } else {
                        "每个账号的账单、会员、预算、预付款和亲属卡数据彼此完全隔离。"
                    },
                    fontSize = 11.sp,
                    color = sem.textMuted,
                    lineHeight = 15.sp
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                onClick = {
                    val u = username.trim()
                    if (u.length < 2) {
                        errorMsg = "账号名称至少需要 2 个字符"
                        return@Button
                    }
                    if (password.isBlank() || (mode == 1 && password.length < 6)) {
                        errorMsg = if (mode == 1) "新密码至少需要 6 位" else "请输入密码"
                        return@Button
                    }
                    if (mode == 1 && inviteCode.trim().isBlank()) {
                        errorMsg = "请输入邀请码"
                        return@Button
                    }
                    submitting = true
                    errorMsg = ""
                    scope.launch(Dispatchers.IO) {
                        val client = BackendClient(prefs)
                        val res = if (mode == 0) {
                            client.login(u, password)
                        } else {
                            client.register(u, password, displayName.trim(), inviteCode.trim())
                        }
                        withContext(Dispatchers.Main) {
                            submitting = false
                            if (res.ok && res.user != null) {
                                onSuccess(res)
                            } else {
                                errorMsg = res.error.ifBlank { "操作失败" }
                            }
                        }
                    }
                }
            ) {
                Text(
                    if (submitting) "提交中..." else if (mode == 0) "立即登录" else "注册并登录",
                    maxLines = 1,
                    softWrap = false
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text("取消", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
private fun ChangePasswordDialog(
    prefs: Prefs,
    username: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var oldPwd by remember { mutableStateOf("") }
    var newPwd by remember { mutableStateOf("") }
    var confirmPwd by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("修改「$username」密码", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = oldPwd,
                    onValueChange = { oldPwd = it; errorMsg = "" },
                    label = { Text("当前原密码", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPwd,
                    onValueChange = { newPwd = it; errorMsg = "" },
                    label = { Text("新密码（至少 6 位）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPwd,
                    onValueChange = { confirmPwd = it; errorMsg = "" },
                    label = { Text("再次确认新密码", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorMsg.isNotBlank()) {
                    Text(errorMsg, fontSize = 12.sp, color = sem.dangerText)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                onClick = {
                    if (oldPwd.isBlank()) {
                        errorMsg = "请输入当前原密码"
                        return@Button
                    }
                    if (newPwd.length < 6) {
                        errorMsg = "新密码至少需要 6 位"
                        return@Button
                    }
                    if (newPwd != confirmPwd) {
                        errorMsg = "两次输入的新密码不一致"
                        return@Button
                    }
                    submitting = true
                    scope.launch(Dispatchers.IO) {
                        val (ok, msg) = BackendClient(prefs).changePassword(oldPwd, newPwd)
                        withContext(Dispatchers.Main) {
                            submitting = false
                            if (ok) {
                                Toast.makeText(context, "密码修改成功！", Toast.LENGTH_SHORT).show()
                                onDismiss()
                            } else {
                                errorMsg = msg
                            }
                        }
                    }
                }
            ) {
                Text(if (submitting) "保存中..." else "确认修改", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text("取消", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
private fun EditInviteCodeDialog(
    currentCode: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    val sem = LocalLedgerColors.current
    var code by remember { mutableStateOf(currentCode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置新账号注册邀请码", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("邀请码（留空则暂停新注册）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "将邀请码发给家人/朋友后，他们可在 App「设置 → 切换/注册账号」里凭此码开通独立账本。",
                    fontSize = 11.sp,
                    color = sem.textMuted,
                    lineHeight = 15.sp
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(code.trim()) }) {
                Text("保存", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
private fun ActiveSessionsDialog(
    prefs: Prefs,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var sessions by remember { mutableStateOf<List<AuthSessionItem>>(emptyList()) }
    var errorMsg by remember { mutableStateOf("") }

    fun reload() {
        loading = true
        errorMsg = ""
        scope.launch(Dispatchers.IO) {
            val (items, err) = BackendClient(prefs).fetchAuthSessions()
            withContext(Dispatchers.Main) {
                loading = false
                if (items != null) {
                    sessions = items
                } else {
                    errorMsg = err ?: "获取设备列表失败"
                }
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("已登录设备会话", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    loading -> Text("正在加载在线设备...", fontSize = 12.sp, color = sem.textMuted)
                    errorMsg.isNotBlank() -> Text(errorMsg, fontSize = 12.sp, color = sem.dangerText)
                    sessions.isEmpty() -> Text("当前无账号登录会话记录（或正在使用旧全局密钥直连）", fontSize = 12.sp, color = sem.textMuted)
                    else -> {
                        sessions.forEach { s ->
                            val lastSeen = if (s.lastUsedAt > 0L) fmt.format(Date(s.lastUsedAt)) else "未知"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(sem.cardBg)
                                    .border(0.75.dp, sem.border, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = s.deviceName.ifBlank { "未命名设备" },
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = sem.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (s.isCurrent) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(sem.selectedBg)
                                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                            ) {
                                                Text("本机", fontSize = 9.sp, color = sem.accent, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    Text(
                                        text = "最近活跃：$lastSeen",
                                        fontSize = 11.sp,
                                        color = sem.textMuted
                                    )
                                }
                                if (!s.isCurrent) {
                                    TextButton(
                                        enabled = !busy,
                                        onClick = {
                                            busy = true
                                            scope.launch(Dispatchers.IO) {
                                                val (ok, msg) = BackendClient(prefs).revokeAuthSession(s.id)
                                                withContext(Dispatchers.Main) {
                                                    busy = false
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                    if (ok) reload()
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("下线", fontSize = 12.sp, color = sem.dangerText)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (sessions.any { !it.isCurrent }) {
                Button(
                    enabled = !busy && !loading,
                    onClick = {
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val (count, err) = BackendClient(prefs).revokeOtherSessions()
                            withContext(Dispatchers.Main) {
                                busy = false
                                if (count != null) {
                                    Toast.makeText(context, "已下线其他 $count 台设备", Toast.LENGTH_SHORT).show()
                                    reload()
                                } else {
                                    Toast.makeText(context, err ?: "操作失败", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) {
                    Text(if (busy) "处理中..." else "下线其他全部设备", maxLines = 1, softWrap = false)
                }
            } else {
                Button(onClick = onDismiss) {
                    Text("关闭", maxLines = 1, softWrap = false)
                }
            }
        },
        dismissButton = {
            if (sessions.any { !it.isCurrent }) {
                TextButton(enabled = !busy, onClick = onDismiss) {
                    Text("关闭", maxLines = 1, softWrap = false)
                }
            }
        }
    )
}
