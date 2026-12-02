package com.autoledger.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.autoledger.BuildConfig
import com.autoledger.data.AppUpdateInfo
import com.autoledger.data.AppUpdater
import com.autoledger.data.AuthLoginResult
import com.autoledger.data.AuthMeData
import com.autoledger.data.BackendClient
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.LanDiscovery
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.OtpStatusData
import com.autoledger.data.Prefs
import com.autoledger.notification.HyperFocusHelper
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.parser.BankSmsParser
import com.autoledger.parser.ParsedPayment
import com.autoledger.service.CapturePipeline
import com.autoledger.service.PaymentAccessibilityService
import com.autoledger.service.RootKeepAliveHelper
import com.autoledger.service.SmsInboxObserver
import com.autoledger.service.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

@Composable
fun SettingsAndSystemTab(
    prefs: Prefs,
    themeMode: String,
    accentTheme: String,
    authMe: AuthMeData?,
    currentDisplayName: String,
    currentUsername: String,
    isAdminUser: Boolean,
    monthlyBudgetCents: Long,
    custodyName: String,
    onSwitchAccountSuccess: (AuthLoginResult) -> Unit,
    onChangeThemeMode: (String) -> Unit,
    onChangeAccentTheme: (String) -> Unit,
    hideAmounts: Boolean = false,
    onChangeHideAmounts: (Boolean) -> Unit = {},
    notifyAppUpdate: Boolean,
    onChangeNotifyAppUpdate: (Boolean) -> Unit,
    otpStatus: OtpStatusData,
    onOpenOtpVault: () -> Unit,
    onRefreshOtpStatus: () -> Unit,
    onOpenBudgetDialog: () -> Unit,
    onOpenHistoryImport: () -> Unit,
    onOpenUpdateDialog: (AppUpdateInfo) -> Unit,
    onSettingsSaved: () -> Unit
) {
    var subTab by remember { mutableIntStateOf(0) } // 0=常规与同步, 1=监控与日志

    Column(modifier = Modifier.fillMaxSize()) {
        PulseSubTabRow(
            tabs = listOf("常规与同步" to null, "监控与日志" to null),
            selected = subTab,
            onSelect = { subTab = it }
        )

        AnimatedContent(
            targetState = subTab,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.08f)
            },
            label = "settings_subtab_content"
        ) { activeSubTab ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                when (activeSubTab) {
                    0 -> AppearanceAndConnectionSection(
                        prefs = prefs,
                        themeMode = themeMode,
                        accentTheme = accentTheme,
                        authMe = authMe,
                        currentDisplayName = currentDisplayName,
                        currentUsername = currentUsername,
                        isAdminUser = isAdminUser,
                        monthlyBudgetCents = monthlyBudgetCents,
                        custodyName = custodyName,
                        onSwitchAccountSuccess = onSwitchAccountSuccess,
                        onChangeThemeMode = onChangeThemeMode,
                        onChangeAccentTheme = onChangeAccentTheme,
                        hideAmounts = hideAmounts,
                        onChangeHideAmounts = onChangeHideAmounts,
                        notifyAppUpdate = notifyAppUpdate,
                        onChangeNotifyAppUpdate = onChangeNotifyAppUpdate,
                        otpStatus = otpStatus,
                        onOpenOtpVault = onOpenOtpVault,
                        onRefreshOtpStatus = onRefreshOtpStatus,
                        onOpenBudgetDialog = onOpenBudgetDialog,
                        onOpenHistoryImport = onOpenHistoryImport,
                        onOpenUpdateDialog = onOpenUpdateDialog,
                        onJumpToMonitor = { subTab = 1 },
                        onSettingsSaved = onSettingsSaved
                    )
                    else -> {
                        PermissionsAndMonitoringSection(prefs = prefs)
                        SimulationAndLogsSection(prefs = prefs)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun AppearanceAndConnectionSection(
    prefs: Prefs,
    themeMode: String,
    accentTheme: String,
    authMe: AuthMeData?,
    currentDisplayName: String,
    currentUsername: String,
    isAdminUser: Boolean,
    monthlyBudgetCents: Long,
    custodyName: String,
    onSwitchAccountSuccess: (AuthLoginResult) -> Unit,
    onChangeThemeMode: (String) -> Unit,
    onChangeAccentTheme: (String) -> Unit,
    hideAmounts: Boolean = false,
    onChangeHideAmounts: (Boolean) -> Unit = {},
    notifyAppUpdate: Boolean,
    onChangeNotifyAppUpdate: (Boolean) -> Unit,
    otpStatus: OtpStatusData,
    onOpenOtpVault: () -> Unit,
    onRefreshOtpStatus: () -> Unit,
    onOpenBudgetDialog: () -> Unit,
    onOpenHistoryImport: () -> Unit,
    onOpenUpdateDialog: (AppUpdateInfo) -> Unit,
    onJumpToMonitor: () -> Unit,
    onSettingsSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var expandedSection by remember { mutableStateOf<String?>(null) } // account | server | otp | llm | ota
    var otaCheckStatus by remember { mutableStateOf("") }
    var hotRulesVer by remember { mutableIntStateOf(prefs.hotRulesVersion) }

    var deviceName by remember { mutableStateOf(prefs.deviceName) }
    var serverUrl by remember { mutableStateOf(prefs.serverUrl) }
    var fallbackServerUrl by remember { mutableStateOf(prefs.fallbackServerUrl) }
    var autoDiscoverLan by remember { mutableStateOf(prefs.autoDiscoverLan) }
    var apiToken by remember { mutableStateOf(prefs.apiToken) }
    var transportEncEnabled by remember { mutableStateOf(prefs.transportEncryptionEnabled) }
    var transportSecret by remember { mutableStateOf(prefs.transportSecret) }
    var showTransportSecret by remember { mutableStateOf(false) }
    var llmEnabled by remember { mutableStateOf(prefs.llmEnabled) }
    var llmUrl by remember { mutableStateOf(prefs.llmBaseUrl) }
    var llmModel by remember { mutableStateOf(prefs.llmVisionModel) }
    var llmKey by remember { mutableStateOf(prefs.llmApiKey) }
    var testResult by remember { mutableStateOf("") }
    var llmTestResult by remember { mutableStateOf("") }
    var isTestingLlm by remember { mutableStateOf(false) }

    val accessibilityRunning = PaymentAccessibilityService.isRunning
    val accessibilityInSystem = remember { RootKeepAliveHelper.isAccessibilityEnabledInSystem(context) }
    val smsPermOk = remember {
        SmsInboxObserver.hasReadSmsPermission(context) && SmsInboxObserver.hasReceiveSmsPermission(context)
    }
    val isCloudMode = !BackendClient.isPrivateLanUrl(serverUrl)
    val hostPreview = serverUrl.removePrefix("https://").removePrefix("http://").trimEnd('/').ifBlank { "未配置" }

    fun saveConnection() {
        prefs.deviceName = deviceName
        prefs.serverUrl = serverUrl
        prefs.fallbackServerUrl = fallbackServerUrl
        prefs.autoDiscoverLan = autoDiscoverLan
        prefs.apiToken = apiToken
        prefs.transportEncryptionEnabled = transportEncEnabled
        prefs.transportSecret = transportSecret
        prefs.llmEnabled = llmEnabled
        prefs.llmBaseUrl = llmUrl.ifBlank { "https://api.deepseek.com/v1" }
        prefs.llmModel = llmModel.ifBlank { "deepseek-flash" }
        prefs.llmVisionModel = llmModel.ifBlank { "deepseek-flash" }
        prefs.llmApiKey = llmKey
        onSettingsSaved()
        Toast.makeText(context, "配置已保存", Toast.LENGTH_SHORT).show()
    }

    fun checkOtaNow() {
        otaCheckStatus = "正在同步热更新规则并检查增量/新版本..."
        expandedSection = "ota"
        scope.launch(Dispatchers.IO) {
            val rv = AppUpdater.syncHotRules(prefs)
            val (upd, err) = AppUpdater.checkLatestUpdate(prefs, context)
            withContext(Dispatchers.Main) {
                hotRulesVer = rv
                when {
                    err != null -> otaCheckStatus = "检查失败：$err"
                    upd == null || !upd.available -> otaCheckStatus = "当前已是最新 v${BuildConfig.VERSION_NAME}（热规则 r$rv）"
                    upd.hasNewerVersion() -> {
                        otaCheckStatus = "发现新版本 v${upd.versionName} (${upd.preferredDownloadLabel()})"
                        onOpenUpdateDialog(upd)
                    }
                    else -> otaCheckStatus = "当前已是最新 v${BuildConfig.VERSION_NAME}（云端 v${upd.versionName}，热规则 r$rv）"
                }
            }
        }
    }

    // 合并 3 列系统健康条（单一分组卡片 + 极细竖向分割线）
    val syncValue = when {
        transportEncEnabled && transportSecret.isNotBlank() -> "AES 加密"
        isCloudMode -> "云端直连"
        else -> "局域网"
    }
    val syncSeverity = if (serverUrl.isNotBlank()) LedgerSeverity.Ok else LedgerSeverity.Watch

    val accValue = when {
        accessibilityRunning -> "运行中"
        accessibilityInSystem -> "需拉活"
        else -> "未开启"
    }
    val accSeverity = when {
        accessibilityRunning -> LedgerSeverity.Ok
        accessibilityInSystem -> LedgerSeverity.Critical
        else -> LedgerSeverity.Watch
    }

    val otpValue = when {
        prefs.otpSenderEnabled && smsPermOk -> "发件就绪"
        prefs.otpSenderEnabled -> "缺短信权限"
        else -> "仅接收"
    }
    val otpSeverity = if (prefs.otpSenderEnabled && !smsPermOk) LedgerSeverity.Watch else LedgerSeverity.Ok

    PulseGroupedSurface {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            HealthStripCell(
                label = "云端连接",
                value = syncValue,
                detail = hostPreview,
                severity = syncSeverity,
                modifier = Modifier.weight(1f),
                onClick = { expandedSection = if (expandedSection == "server") null else "server" }
            )
            VerticalDivider(
                modifier = Modifier.fillMaxHeight(),
                thickness = 0.75.dp,
                color = sem.divider
            )
            HealthStripCell(
                label = "无障碍服务",
                value = accValue,
                detail = if (accessibilityRunning) "监听正常" else "点击检查",
                severity = accSeverity,
                modifier = Modifier.weight(1f),
                onClick = onJumpToMonitor
            )
            VerticalDivider(
                modifier = Modifier.fillMaxHeight(),
                thickness = 0.75.dp,
                color = sem.divider
            )
            HealthStripCell(
                label = "短信中继",
                value = otpValue,
                detail = "${otpStatus.count} 条待取",
                severity = otpSeverity,
                modifier = Modifier.weight(1f),
                onClick = { expandedSection = if (expandedSection == "otp") null else "otp" }
            )
        }
    }

    // 账本与外观
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PulseSectionHeader(title = "账本与外观")
        PulseGroupedSurface {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable { expandedSection = if (expandedSection == "account") null else "account" }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("当前账号", style = PulseType.rowTitle, color = sem.textPrimary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "$currentDisplayName${if (isAdminUser) " · 管理员" else ""}",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                    PulseRotatingChevron(
                        expanded = expandedSection == "account",
                        tint = sem.textMuted,
                        size = 18.dp
                    )
                }
            }
            PulseExpandableContent(visible = expandedSection == "account") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    AccountSettingsContent(
                        prefs = prefs,
                        authMe = authMe,
                        currentDisplayName = currentDisplayName,
                        currentUsername = currentUsername,
                        isAdmin = isAdminUser,
                        onSwitchAccountSuccess = onSwitchAccountSuccess,
                        onInviteCodeUpdated = onSettingsSaved
                    )
                }
            }

            PulseInsetDivider(start = 16.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(onClick = onOpenBudgetDialog)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("月度预算与代管", style = PulseType.rowTitle, color = sem.textPrimary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val bLabel = if (monthlyBudgetCents > 0L) displayMoneyYuan(monthlyBudgetCents, whole = true) else "未设定"
                    Text(
                        text = "$bLabel · ${custodyName.take(6)}",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                    Icon(
                        imageVector = LedgerIcons.ChevronRight,
                        contentDescription = null,
                        tint = sem.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            PulseInsetDivider(start = 16.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(onClick = onOpenHistoryImport)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("多截图导入历史账本 / 撤回", style = PulseType.rowTitle, color = sem.textPrimary)
                    Text(
                        text = "多图去重合并 · 冲突选版本 · 支持一键撤回已导入账本",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = LedgerIcons.ChevronRight,
                    contentDescription = null,
                    tint = sem.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }

            PulseInsetDivider(start = 16.dp)

            val themeKeys = listOf("system", "light", "dark")
            val themeIdx = themeKeys.indexOf(themeMode).coerceAtLeast(0)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("深浅色模式", style = PulseType.rowTitle, color = sem.textPrimary)
                PulseSegmentedToggle(
                    options = listOf("跟随", "浅色", "深色"),
                    selected = themeIdx,
                    onSelect = { idx -> onChangeThemeMode(themeKeys[idx]) }
                )
            }

            PulseInsetDivider(start = 16.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("主题强调色", style = PulseType.rowTitle, color = sem.textPrimary)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ACCENT_PRESETS.forEach { preset ->
                        val sel = accentTheme == preset.key
                        val swatch = if (sem.isDark) preset.darkPrimary else preset.lightPrimary
                        val onSwatch = if (sem.isDark) preset.onDarkPrimary else preset.onLightPrimary
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(
                                    width = if (sel) 2.dp else 0.dp,
                                    color = if (sel) sem.textPrimary else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable { onChangeAccentTheme(preset.key) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (sel) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = preset.label,
                                    tint = onSwatch,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }

            PulseInsetDivider(start = 16.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable { onChangeHideAmounts(!hideAmounts) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("隐私模式（一键隐藏金额）", style = PulseType.rowTitle, color = sem.textPrimary)
                    Text(
                        text = "全应用金额脱敏为 ¥****，也可在首页与会员页点眼睛图标秒切",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = hideAmounts,
                    onCheckedChange = onChangeHideAmounts
                )
            }
        }
    }

    // 同步与扩展服务
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PulseSectionHeader(title = "同步与扩展服务")
        PulseGroupedSurface {
            val srvSummary = "$hostPreview · ${if (transportEncEnabled && transportSecret.isNotBlank()) "全链路加密" else if (isCloudMode) "云端模式" else "局域网"}"
            SettingsExpandableHeader(
                title = "云端同步服务器",
                subtitle = srvSummary,
                expanded = expandedSection == "server",
                onClick = { expandedSection = if (expandedSection == "server") null else "server" }
            )
            PulseExpandableContent(visible = expandedSection == "server") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("主地址（云服务器 IP:8765 或 局域网/HTTPS）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = fallbackServerUrl,
                        onValueChange = { fallbackServerUrl = it },
                        label = { Text("备用固定域名（换IP自动切 .local）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    CompactSwitchRow("换 IP 时自动扫描 Wi-Fi 找回", autoDiscoverLan) {
                        autoDiscoverLan = it
                        prefs.autoDiscoverLan = it
                    }
                    CompactSwitchRow("账单全链路加密 (AES-256-GCM)", transportEncEnabled) {
                        transportEncEnabled = it
                        prefs.transportEncryptionEnabled = it
                    }
                    if (transportEncEnabled || transportSecret.isNotBlank()) {
                        OutlinedTextField(
                            value = transportSecret,
                            onValueChange = { transportSecret = it },
                            label = { Text("传输加密密钥（与云端 TRANSPORT_SECRET 一致）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true,
                            visualTransformation = if (showTransportSecret) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                TextButton(onClick = { showTransportSecret = !showTransportSecret }) {
                                    Text(if (showTransportSecret) "隐藏" else "显示", style = PulseType.label, maxLines = 1, softWrap = false)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = apiToken,
                        onValueChange = { apiToken = it },
                        label = { Text("API_TOKEN（服务器兜底密钥）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("本机名称（如：主力机 / 副机）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { saveConnection() },
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = sem.accent,
                                contentColor = sem.onAccent
                            )
                        ) { Text("保存配置", style = PulseType.button, maxLines = 1, softWrap = false) }
                        OutlinedButton(
                            onClick = {
                                saveConnection()
                                testResult = "测试连接中..."
                                scope.launch(Dispatchers.IO) {
                                    val (ok, msg) = BackendClient(prefs).testConnection()
                                    withContext(Dispatchers.Main) {
                                        serverUrl = prefs.serverUrl
                                        testResult = (if (ok) "连接正常：" else "连接失败：") + msg
                                        if (ok) onSettingsSaved()
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) { Text("测试连通性", style = PulseType.button, maxLines = 1, softWrap = false) }
                    }
                    OutlinedButton(
                        onClick = {
                            testResult = "正在扫描当前 Wi-Fi 网段..."
                            scope.launch(Dispatchers.IO) {
                                val found = LanDiscovery.discoverServerUrl(
                                    port = 8765,
                                    candidateUrls = listOfNotNull(fallbackServerUrl.takeIf { it.isNotBlank() })
                                )
                                withContext(Dispatchers.Main) {
                                    if (found != null) {
                                        serverUrl = found
                                        prefs.serverUrl = found
                                        testResult = "已自动发现并更新地址：$found"
                                        SyncWorker.enqueueNow(context, forceAllAwaiting = true)
                                        onSettingsSaved()
                                    } else {
                                        testResult = "未扫到局域网服务器，请确认在同一 Wi-Fi 下"
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("扫描当前 Wi-Fi 自动发现局域网服务器", style = PulseType.label, maxLines = 1, softWrap = false)
                    }
                    if (testResult.isNotBlank()) {
                        Text(testResult, style = PulseType.caption, color = sem.textSecondary)
                    }
                }
            }

            PulseInsetDivider(start = 16.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable { expandedSection = if (expandedSection == "otp") null else "otp" }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("加密短信验证码中继", style = PulseType.rowTitle, color = sem.textPrimary)
                    Text(
                        text = "${if (prefs.otpSenderEnabled) "发件已开" else "仅接收"} · ChaCha20 · ${otpStatus.count} 条待取",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.selectedBg)
                        .clickable(onClick = onOpenOtpVault)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (otpStatus.count > 0) "收件箱 (${otpStatus.count})" else "收件箱",
                        style = PulseType.tab,
                        color = sem.onAccentContainer,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            PulseExpandableContent(visible = expandedSection == "otp") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    OtpRelaySettingsContent(
                        prefs = prefs,
                        otpStatus = otpStatus,
                        onOpenVault = onOpenOtpVault,
                        onRefreshStatus = onRefreshOtpStatus
                    )
                }
            }

            PulseInsetDivider(start = 16.dp)

            SettingsExpandableHeader(
                title = "DeepSeek Flash 识图",
                subtitle = "${llmModel.ifBlank { "deepseek-flash" }} · ${if (llmKey.isNotBlank()) "已配置密钥" else "未填密钥"}",
                expanded = expandedSection == "llm",
                onClick = { expandedSection = if (expandedSection == "llm") null else "llm" }
            )
            PulseExpandableContent(visible = expandedSection == "llm") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = llmUrl,
                        onValueChange = { llmUrl = it },
                        label = { Text("DeepSeek Base URL", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = llmModel,
                        onValueChange = { llmModel = it },
                        label = { Text("视觉识图模型（默认 deepseek-flash）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = llmKey,
                        onValueChange = { llmKey = it },
                        label = { Text("DeepSeek API Key（sk-...）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    CompactSwitchRow("同时用于账单消费目的 AI 推断", llmEnabled) {
                        llmEnabled = it
                        prefs.llmEnabled = it
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                saveConnection()
                                llmTestResult = "正在同步配置至服务器..."
                                scope.launch(Dispatchers.IO) {
                                    val synced = BackendClient(prefs).syncLlmSettingsToDocker(
                                        enabled = llmEnabled,
                                        baseUrlStr = llmUrl.ifBlank { "https://api.deepseek.com/v1" },
                                        model = llmModel.ifBlank { "deepseek-flash" },
                                        visionModel = llmModel.ifBlank { "deepseek-flash" },
                                        apiKey = llmKey
                                    )
                                    withContext(Dispatchers.Main) {
                                        llmTestResult = if (synced) "已保存本机并同步至服务器" else "已保存本机（未连服务器，直连识图仍可用）"
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1.2f)
                                .height(40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = sem.accent,
                                contentColor = sem.onAccent
                            )
                        ) { Text("保存并同步", style = PulseType.button, maxLines = 1, softWrap = false) }
                        OutlinedButton(
                            enabled = !isTestingLlm,
                            onClick = {
                                saveConnection()
                                isTestingLlm = true
                                llmTestResult = "正在测试 DeepSeek Flash 连通性..."
                                scope.launch(Dispatchers.IO) {
                                    val (ok, msg) = BackendClient(prefs).testDeepSeekFlash()
                                    withContext(Dispatchers.Main) {
                                        isTestingLlm = false
                                        llmTestResult = (if (ok) "连通正常：" else "测试失败：") + msg
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(0.9f)
                                .height(40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            if (isTestingLlm) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = sem.accent
                                    )
                                    Text("测试中", style = PulseType.button, maxLines = 1, softWrap = false)
                                }
                            } else {
                                Text("测试连通", style = PulseType.button, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    if (isTestingLlm) {
                        InlineDeepSeekLoadingBanner(
                            progressText = llmTestResult,
                            isAiActive = true
                        )
                    } else if (llmTestResult.isNotBlank()) {
                        Text(llmTestResult, style = PulseType.caption, color = sem.textSecondary)
                    }
                }
            }

            PulseInsetDivider(start = 16.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable { expandedSection = if (expandedSection == "ota") null else "ota" }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("版本与增量热更新", style = PulseType.rowTitle, color = sem.textPrimary)
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (b${BuildConfig.VERSION_CODE}) · 热配置 r$hotRulesVer · 支持增量补丁",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "检查更新",
                    style = PulseType.tab,
                    color = sem.accent,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.clickable { checkOtaNow() }
                )
            }
            PulseExpandableContent(visible = expandedSection == "ota") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CompactSwitchRow("顶部自动提示新版本更新通知", notifyAppUpdate) {
                        onChangeNotifyAppUpdate(it)
                    }
                    if (otaCheckStatus.isNotBlank()) {
                        Text(otaCheckStatus, style = PulseType.caption, color = sem.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthStripCell(
    label: String,
    value: String,
    detail: String,
    severity: LedgerSeverity,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            SeverityGlyph(level = severity, glyphSize = 8.dp)
            Text(
                text = label,
                style = PulseType.caption,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = value,
            style = PulseType.tab,
            color = sem.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = detail,
            style = PulseType.caption,
            color = sem.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SettingsExpandableHeader(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = PulseType.rowTitle, color = sem.textPrimary)
            Text(
                text = subtitle,
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        PulseRotatingChevron(
            expanded = expanded,
            tint = sem.textMuted,
            size = 18.dp
        )
    }
}

@Composable
fun AppOtaUpdateDialog(
    prefs: Prefs,
    info: AppUpdateInfo,
    onDismiss: () -> Unit,
    onDisableUpdateNotify: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var statusMsg by remember { mutableStateOf("") }
    var downloadedFile by remember { mutableStateOf<File?>(null) }

    fun startDownload(useRootInstall: Boolean) {
        downloading = true
        progress = 0
        statusMsg = if (info.hasUsablePatch()) {
            "正在拉取增量差分补丁 (${info.formattedPatchSizeMb()})..."
        } else {
            "正在从服务器下载安装包 (${info.formattedSizeMb()})..."
        }
        scope.launch(Dispatchers.IO) {
            val (file, err) = AppUpdater.downloadAndVerifyApk(
                context = context,
                prefs = prefs,
                info = info,
                onStageHint = { hint -> scope.launch(Dispatchers.Main) { statusMsg = hint } },
                onProgress = { pct -> scope.launch(Dispatchers.Main) { progress = pct } }
            )
            if (file == null) {
                withContext(Dispatchers.Main) {
                    downloading = false
                    statusMsg = err ?: "下载失败"
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                downloadedFile = file
                downloading = false
            }
            if (useRootInstall) {
                withContext(Dispatchers.Main) { statusMsg = "SHA-256 校验通过，正在 Root 静默覆盖安装..." }
                val (ok, msg) = AppUpdater.installViaRootSilent(file)
                withContext(Dispatchers.Main) {
                    statusMsg = msg
                    if (!ok) {
                        val (_, sysMsg) = AppUpdater.launchSystemInstall(context, file)
                        statusMsg = sysMsg
                    }
                }
            } else {
                withContext(Dispatchers.Main) {
                    val (launched, msg) = AppUpdater.launchSystemInstall(context, file)
                    statusMsg = if (launched) "SHA-256 校验通过，$msg" else msg
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        title = {
            Text(
                "发现新版本 v${info.versionName}",
                style = PulseType.titleSmall,
                maxLines = 1,
                softWrap = false
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val sizeLine = if (info.hasUsablePatch()) {
                    "当前 v${BuildConfig.VERSION_NAME} -> 新版 v${info.versionName}（增量补丁 ${info.formattedPatchSizeMb()}，省去全量 ${info.formattedSizeMb()}）"
                } else {
                    "当前 v${BuildConfig.VERSION_NAME} -> 新版 v${info.versionName}（${info.formattedSizeMb()}，同签名免重授权）"
                }
                Text(
                    sizeLine,
                    style = PulseType.meta,
                    color = if (info.hasUsablePatch()) sem.accent else sem.textMuted
                )
                if (info.changelog.isNotBlank()) {
                    Text(info.changelog, style = PulseType.body, color = sem.textPrimary)
                }
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("更新进度：$progress%", style = PulseType.meta, color = sem.accent)
                }
                if (statusMsg.isNotBlank()) {
                    Text(statusMsg, style = PulseType.meta, color = sem.textSecondary)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (prefs.rootKeepAlive && !downloading) {
                    OutlinedButton(
                        onClick = {
                            val existing = downloadedFile
                            if (existing != null && existing.exists()) {
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = AppUpdater.installViaRootSilent(existing)
                                    withContext(Dispatchers.Main) { statusMsg = msg }
                                }
                            } else {
                                startDownload(useRootInstall = true)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) { Text("Root 静默安装", style = PulseType.label, maxLines = 1, softWrap = false) }
                }
                Button(
                    enabled = !downloading,
                    onClick = {
                        val existing = downloadedFile
                        if (existing != null && existing.exists()) {
                            val (_, msg) = AppUpdater.launchSystemInstall(context, existing)
                            statusMsg = msg
                        } else {
                            startDownload(useRootInstall = false)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = sem.accent,
                        contentColor = sem.onAccent
                    )
                ) {
                    Text(
                        if (downloadedFile != null) "立即安装" else if (info.hasUsablePatch()) "增量更新" else "下载并更新",
                        style = PulseType.label,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(enabled = !downloading, onClick = onDisableUpdateNotify) {
                    Text("关闭提醒", style = PulseType.label, color = sem.textMuted, maxLines = 1, softWrap = false)
                }
                TextButton(enabled = !downloading, onClick = onDismiss) {
                    Text("稍后", style = PulseType.label, maxLines = 1, softWrap = false)
                }
            }
        }
    )
}

private data class PermissionCheckItem(
    val title: String,
    val desc: String,
    val granted: Boolean,
    val critical: Boolean = false,
    val onGrant: () -> Unit
)

@Composable
private fun PermissionsAndMonitoringSection(prefs: Prefs) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var refreshTick by remember { mutableIntStateOf(0) }
    var rootStatusMsg by remember { mutableStateOf("") }
    var pickupLiveDiagMsg by remember { mutableStateOf("") }
    var showGrantedPerms by remember { mutableStateOf(false) }

    var watchWechat by remember { mutableStateOf(prefs.watchWechat) }
    var watchAlipay by remember { mutableStateOf(prefs.watchAlipay) }
    var watchSms by remember { mutableStateOf(prefs.watchBankSms) }
    var watchPickupSms by remember { mutableStateOf(prefs.watchPickupSms) }
    var pickupLiveCapsule by remember { mutableStateOf(prefs.pickupLiveCapsuleEnabled) }
    var watchNotif by remember { mutableStateOf(prefs.watchNotificationFallback) }
    var enableOcr by remember { mutableStateOf(prefs.enableOcrFallback) }
    var rootKeepAlive by remember { mutableStateOf(prefs.rootKeepAlive) }
    var enableHyperFocus by remember { mutableStateOf(prefs.enableHyperFocus) }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshTick++ }

    val notifGranted = remember(refreshTick) { LedgerNotificationHelper.canPostNotifications(context) }
    val smsGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
    }
    val accessibilityRunning = remember(refreshTick) { PaymentAccessibilityService.isRunning }
    val accessibilityInSystem = remember(refreshTick) { RootKeepAliveHelper.isAccessibilityEnabledInSystem(context) }
    val notifListenerOk = remember(refreshTick) {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
    val batteryIgnored = remember(refreshTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }
    val isXiaomi = remember { HyperFocusHelper.isXiaomiFamily() }
    val hyperFocusGranted = remember(refreshTick) { HyperFocusHelper.hasSystemFocusPermission(context) }
    val hyperIslandSupported = remember(refreshTick) { HyperFocusHelper.isSupportSuperIsland(context) }
    val promotedNotifAllowed = remember(refreshTick) { LedgerNotificationHelper.canPostPromotedNotifications(context) }
    val nowBarGateState = remember(refreshTick) { LedgerNotificationHelper.getNowBarGateState(context) }

    fun syncLocalSwitchesFromPrefs() {
        watchWechat = prefs.watchWechat
        watchAlipay = prefs.watchAlipay
        watchSms = prefs.watchBankSms
        watchPickupSms = prefs.watchPickupSms
        pickupLiveCapsule = prefs.pickupLiveCapsuleEnabled
        watchNotif = prefs.watchNotificationFallback
        enableOcr = prefs.enableOcrFallback
        rootKeepAlive = prefs.rootKeepAlive
        enableHyperFocus = prefs.enableHyperFocus
        refreshTick++
    }

    val isSecondaryPreset = remember(refreshTick, watchAlipay, rootKeepAlive) {
        prefs.deviceName.contains("副机") ||
            (watchAlipay && rootKeepAlive && !watchWechat)
    }

    // 本机分工预设
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PulseSectionHeader(title = "本机分工预设")
        PulseGroupedSurface {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("设备分工模式", style = PulseType.rowTitle, color = sem.textPrimary)
                        Text("当前标识：${prefs.deviceName}", style = PulseType.meta, color = sem.textMuted)
                    }
                    PulseSegmentedToggle(
                        options = listOf("主力机模式", "副机模式"),
                        selected = if (isSecondaryPreset) 1 else 0,
                        onSelect = { idx ->
                            if (idx == 0) {
                                prefs.applyPrimaryPhonePreset()
                                syncLocalSwitchesFromPrefs()
                                Toast.makeText(context, "已设为主力机模式：微信 + 银行短信", Toast.LENGTH_SHORT).show()
                            } else {
                                prefs.applySecondaryPhonePreset()
                                syncLocalSwitchesFromPrefs()
                                Toast.makeText(context, "已设为副机模式：支付宝 + Root保活 + 焦点通知", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
                Text(
                    text = "主力机模式侧重微信与银行短信捕获；副机模式侧重支付宝、Root 保活与焦点通知提醒。",
                    style = PulseType.caption,
                    color = sem.textMuted
                )
            }
        }
    }

    // 权限体检（异常优先：缺项直接展开，已就绪项默认折叠为 1 行）
    val allPerms = buildList {
        add(
            PermissionCheckItem(
                title = "记账横幅通知",
                desc = "支付成功后弹出确认横幅及会员到期提醒",
                granted = notifGranted,
                onGrant = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    } else {
                        openAppNotificationSettings(context)
                    }
                }
            )
        )
        add(
            PermissionCheckItem(
                title = "无障碍识别服务",
                desc = if (accessibilityInSystem) {
                    "开关已开但进程被系统回收，请点下方拉活或重开无障碍"
                } else {
                    "用于自动捕获微信/支付宝支付完成页与离线 OCR"
                },
                granted = accessibilityRunning,
                critical = !accessibilityRunning && accessibilityInSystem,
                onGrant = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            )
        )
        if (watchSms) {
            add(
                PermissionCheckItem(
                    title = "短信读取权限",
                    desc = "监控 95588 工行与 95555 招行扣款短信",
                    granted = smsGranted,
                    onGrant = {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
                    }
                )
            )
        }
        add(
            PermissionCheckItem(
                title = "通知读取权限",
                desc = "补齐地铁/乘车码/免密支付与亲属卡扣款通知",
                granted = notifListenerOk,
                onGrant = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            )
        )
        add(
            PermissionCheckItem(
                title = "电池不受限制",
                desc = "建议加入从不休眠/自启动名单，防止后台中断",
                granted = batteryIgnored,
                onGrant = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    context.startActivity(intent)
                }
            )
        )
        if (promotedNotifAllowed != null) {
            add(
                PermissionCheckItem(
                    title = "系统实时胶囊通知 (Live Updates)",
                    desc = if (promotedNotifAllowed) {
                        "已允许常驻状态栏胶囊与实况卡片"
                    } else {
                        "需在系统实时通知设置中允许本应用展示实时状态栏胶囊"
                    },
                    granted = promotedNotifAllowed,
                    onGrant = { LedgerNotificationHelper.openPromotedNotificationSettings(context) }
                )
            )
        }
        if (nowBarGateState == LedgerNotificationHelper.NowBarGateState.DISABLED ||
            nowBarGateState == LedgerNotificationHelper.NowBarGateState.DEVELOPER_OPTIONS_OFF
        ) {
            add(
                PermissionCheckItem(
                    title = "左上角胶囊 / Now Bar 门控",
                    desc = if (nowBarGateState == LedgerNotificationHelper.NowBarGateState.DEVELOPER_OPTIONS_OFF) {
                        "系统默认隐藏第三方胶囊：请先点「关于手机→版本号 7 次」解锁开发者选项，再开「所有应用的实时通知」"
                    } else {
                        "系统默认关闭第三方胶囊：点此直达「开发者选项」开启「所有应用的实时通知 / Live notifications for all apps」"
                    },
                    granted = false,
                    critical = true,
                    onGrant = { LedgerNotificationHelper.openNowBarGateSettings(context) }
                )
            )
        }
        if (isXiaomi || enableHyperFocus) {
            add(
                PermissionCheckItem(
                    title = "澎湃焦点通知 / 超级岛",
                    desc = if (hyperFocusGranted) {
                        if (hyperIslandSupported) "支持超级岛实时展示" else "焦点卡片模式"
                    } else {
                        "国行系统默认拦截未白名单应用：Root 设备在 LSPosed 启用 HyperFocus/HyperIsland（勾选系统界面+本应用）并重启系统界面"
                    },
                    granted = hyperFocusGranted,
                    onGrant = { openAppNotificationSettings(context) }
                )
            )
        }
    }
    val abnormalPerms = allPerms.filter { !it.granted }
    val grantedPerms = allPerms.filter { it.granted }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PulseSectionHeader(
            title = "权限体检（异常优先）",
            count = abnormalPerms.size.takeIf { it > 0 },
            action = "刷新",
            onAction = { refreshTick++ }
        )
        PulseGroupedSurface {
            abnormalPerms.forEachIndexed { idx, item ->
                if (idx > 0) PulseInsetDivider(start = 16.dp)
                AbnormalPermissionRow(item = item)
            }

            if (grantedPerms.isNotEmpty()) {
                if (abnormalPerms.isNotEmpty()) PulseInsetDivider(start = 16.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { showGrantedPerms = !showGrantedPerms }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        SeverityGlyph(level = LedgerSeverity.Ok, glyphSize = 10.dp)
                        Text(
                            text = if (abnormalPerms.isEmpty()) {
                                "全部 ${grantedPerms.size} 项权限已就绪"
                            } else {
                                "其余 ${grantedPerms.size} 项权限已就绪"
                            },
                            style = PulseType.rowTitle,
                            color = sem.textSecondary
                        )
                    }
                    Icon(
                        imageVector = if (showGrantedPerms) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = sem.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (showGrantedPerms) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.subCardBg)
                    ) {
                        grantedPerms.forEachIndexed { idx, item ->
                            if (idx > 0) PulseInsetDivider(start = 36.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    SeverityGlyph(level = LedgerSeverity.Ok, glyphSize = 8.dp)
                                    Text(
                                        text = item.title,
                                        style = PulseType.body,
                                        color = sem.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "已就绪",
                                    style = PulseType.caption,
                                    color = sem.successText,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            if (rootKeepAlive) {
                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                val (_, msg) = RootKeepAliveHelper.ensureAccessibilityEnabledIfRooted(context, forceRebind = true)
                                withContext(Dispatchers.Main) {
                                    rootStatusMsg = msg
                                    refreshTick++
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Root 强制拉活无障碍 & 电池白名单", style = PulseType.label, maxLines = 1, softWrap = false)
                    }
                    if (rootStatusMsg.isNotBlank()) {
                        Text(rootStatusMsg, style = PulseType.caption, color = sem.accent)
                    }
                }
            }
        }
    }

    // 本机捕获源开关
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PulseSectionHeader(title = "本机捕获源")
        PulseGroupedSurface {
            SettingsSwitchRow("监听微信支付", "主力机推荐开启", watchWechat) { watchWechat = it; prefs.watchWechat = it }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("监听支付宝支付", "副机推荐开启", watchAlipay) { watchAlipay = it; prefs.watchAlipay = it }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("监听银行扣款短信", "工行 95588 · 招行 95555", watchSms) { watchSms = it; prefs.watchBankSms = it }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("自动记住短信取件码", "菜鸟 / 丰巢 / 驿站取件码自动置顶首页", watchPickupSms) {
                watchPickupSms = it
                prefs.watchPickupSms = it
            }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("未取快递常驻超级岛 / 状态栏胶囊", "未取件常驻系统超级岛与左上角实时胶囊，取完自动消失", pickupLiveCapsule) {
                pickupLiveCapsule = it
                prefs.pickupLiveCapsuleEnabled = it
                if (!it) {
                    LedgerNotificationHelper.cancelPickupLiveNotification(context)
                } else {
                    scope.launch(Dispatchers.IO) {
                        val list = LedgerDbHelper.getInstance(context).listLocalPickupCodes()
                        LedgerNotificationHelper.syncPickupLiveNotification(context, list, alertOnNew = true, forceRepush = true)
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val db = LedgerDbHelper.getInstance(context)
                            val (remote, _) = BackendClient(prefs).fetchPickupCodes(includePicked = true, limit = 60)
                            val list = if (remote != null) db.replaceSyncedPickupCacheAndMerge(remote) else db.listLocalPickupCodes()
                            val report = LedgerNotificationHelper.diagnoseAndPushPickupLiveNotification(context, list)
                            withContext(Dispatchers.Main) {
                                pickupLiveDiagMsg = report
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("测试推送与诊断", style = PulseType.label, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { LedgerNotificationHelper.openPromotedNotificationSettings(context) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("系统胶囊/通知权限", style = PulseType.label, maxLines = 1, softWrap = false)
                }
            }
            if (nowBarGateState == LedgerNotificationHelper.NowBarGateState.DISABLED ||
                nowBarGateState == LedgerNotificationHelper.NowBarGateState.DEVELOPER_OPTIONS_OFF
            ) {
                Button(
                    onClick = { LedgerNotificationHelper.openNowBarGateSettings(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = if (nowBarGateState == LedgerNotificationHelper.NowBarGateState.DEVELOPER_OPTIONS_OFF) {
                            "去「关于手机」解锁开发者选项 → 开实时通知"
                        } else {
                            "去「开发者选项」开「所有应用的实时通知」"
                        },
                        style = PulseType.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (pickupLiveDiagMsg.isNotBlank()) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = pickupLiveDiagMsg,
                        style = PulseType.meta,
                        color = sem.textSecondary
                    )
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("AutoLedgerLiveDiag", pickupLiveDiagMsg))
                            Toast.makeText(context, "已复制诊断结果", Toast.LENGTH_SHORT).show()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text("复制诊断结果", style = PulseType.caption)
                    }
                }
            }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("通知栏免密/亲属卡补齐", "地铁乘车码、免密支付与亲属卡扣款", watchNotif) {
                watchNotif = it
                prefs.watchNotificationFallback = it
            }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("静默截屏离线 OCR 兜底", "无障碍节点缺失时自动文字识别", enableOcr) {
                enableOcr = it
                prefs.enableOcrFallback = it
            }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("Root 无障碍自动拉活", "Root 设备防系统后台回收", rootKeepAlive) {
                rootKeepAlive = it
                prefs.rootKeepAlive = it
            }
            PulseInsetDivider(start = 16.dp)
            SettingsSwitchRow("澎湃焦点通知 / 超级岛", "小米澎湃系统实时灵动上岛提醒", enableHyperFocus) {
                enableHyperFocus = it
                prefs.enableHyperFocus = it
            }
        }
    }
}

@Composable
private fun AbnormalPermissionRow(item: PermissionCheckItem) {
    val sem = LocalLedgerColors.current
    val level = if (item.critical) LedgerSeverity.Critical else LedgerSeverity.Watch
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = item.onGrant)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(modifier = Modifier.padding(top = 5.dp)) {
                SeverityGlyph(level = level, glyphSize = 10.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    style = PulseType.rowTitle,
                    color = sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.desc,
                    style = PulseType.caption,
                    color = sem.textMuted
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(sem.selectedBg)
                .clickable(onClick = item.onGrant)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "去开启",
                style = PulseType.tab,
                color = sem.onAccentContainer,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, style = PulseType.rowTitle, color = sem.textPrimary)
            Text(subtitle, style = PulseType.caption, color = sem.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CompactSwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = PulseType.body,
            color = sem.textPrimary,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SimulationAndLogsSection(prefs: Prefs) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    val debugLogs by CaptureDebugLog.logs.collectAsState()
    var showSimTools by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PulseSectionHeader(
            title = "实时诊断日志",
            action = if (showSimTools) "收起模拟" else "模拟测试",
            onAction = { showSimTools = !showSimTools }
        )
        PulseGroupedSurface {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "本机：${prefs.deviceName} · 最近 ${debugLogs.size.coerceAtMost(20)} 条",
                        style = PulseType.meta,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "复制",
                            style = PulseType.tab,
                            color = sem.accent,
                            modifier = Modifier.clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("AutoLedgerLogs", CaptureDebugLog.dumpText()))
                                Toast.makeText(context, "已复制诊断日志", Toast.LENGTH_SHORT).show()
                            }
                        )
                        Text(
                            text = "清空",
                            style = PulseType.tab,
                            color = sem.textMuted,
                            modifier = Modifier.clickable { CaptureDebugLog.clear() }
                        )
                    }
                }

                if (showSimTools) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(sem.subCardBg)
                            .border(0.75.dp, sem.border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    CapturePipeline.handleCapturedPayment(
                                        context,
                                        ParsedPayment(2850, "expense", "wechat", "微信零钱", merchant = "老乡鸡(测试)", rawText = "模拟微信支付 ¥28.50")
                                    )
                                    Toast.makeText(context, "已模拟微信支付，请看通知栏", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) { Text("模拟微信 ¥28.5", style = PulseType.caption, maxLines = 1, softWrap = false) }
                            OutlinedButton(
                                onClick = {
                                    CapturePipeline.handleCapturedPayment(
                                        context,
                                        ParsedPayment(3850, "expense", "alipay", "支付宝", merchant = "麦当劳(测试)", rawText = "模拟支付宝 ¥38.50")
                                    )
                                    Toast.makeText(context, "已模拟支付宝支付，请看通知栏/岛", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) { Text("模拟支付宝 ¥38.5", style = PulseType.caption, maxLines = 1, softWrap = false) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    val sms = BankSmsParser.parse(
                                        "95555",
                                        "您账户8888于11月23日12:30在【支付宝-麦当劳】快捷支付扣款人民币38.50元，余额1234.56元。[招商银行]"
                                    )
                                    if (sms != null) {
                                        CapturePipeline.handleCapturedPayment(context, sms)
                                        Toast.makeText(context, "已模拟招行 ¥38.5 短信", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) { Text("模拟招行短信", style = PulseType.caption, maxLines = 1, softWrap = false) }
                            OutlinedButton(
                                onClick = {
                                    CapturePipeline.handleCapturedPayment(
                                        context,
                                        ParsedPayment(
                                            amountCents = 6600,
                                            direction = "expense",
                                            channel = "wechat",
                                            paymentMethod = "微信 · 亲属卡",
                                            merchant = "盒马鲜生(测试)",
                                            rawText = "亲属卡消费 ¥66.00",
                                            owner = "custody"
                                        )
                                    )
                                    Toast.makeText(context, "已模拟亲属卡 ¥66（归入代管）", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) { Text("模拟亲属卡 ¥66", style = PulseType.caption, maxLines = 1, softWrap = false) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 4) }
                                    val exp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                                    LedgerNotificationHelper.showSubscriptionReminderNotification(
                                        context = context,
                                        subId = 9998L,
                                        name = "Apple Music(测试)",
                                        expireDate = exp,
                                        daysLeft = 4,
                                        amountCents = 1200L,
                                        autoRenew = true,
                                        renewMode = "auto",
                                        planRenew = true,
                                        priceEstimated = false
                                    )
                                    Toast.makeText(context, "已发自动续费预警通知", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) { Text("测试自动续费预警", style = PulseType.caption, maxLines = 1, softWrap = false) }
                            OutlinedButton(
                                onClick = {
                                    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 4) }
                                    val exp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                                    LedgerNotificationHelper.showSubscriptionReminderNotification(
                                        context = context,
                                        subId = 9999L,
                                        name = "京东PLUS(测试)",
                                        expireDate = exp,
                                        daysLeft = 4,
                                        amountCents = 9900L,
                                        autoRenew = false,
                                        renewMode = "manual",
                                        planRenew = false,
                                        priceEstimated = true
                                    )
                                    Toast.makeText(context, "已发手动续费询问通知", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) { Text("测试手动续费询问", style = PulseType.caption, maxLines = 1, softWrap = false) }
                        }
                    }
                }

                if (debugLogs.isEmpty()) {
                    Text(
                        text = "暂无事件日志。付款或同步后此处实时显示捕获与上传明细。",
                        style = PulseType.meta,
                        color = sem.textMuted
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(sem.subCardBg)
                            .border(0.75.dp, sem.border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        debugLogs.take(20).forEach { line ->
                            Text(
                                text = line,
                                style = PulseType.mono,
                                color = sem.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    context.startActivity(intent)
}
