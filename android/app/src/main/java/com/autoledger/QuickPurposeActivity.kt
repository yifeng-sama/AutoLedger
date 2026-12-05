package com.autoledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.Prefs
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.service.SyncWorker
import com.autoledger.ui.AutoLedgerTheme
import com.autoledger.ui.LocalLedgerColors

/**
 * 专供澎湃超级岛 / 焦点通知点击「修改目的」时弹出的透明轻输入小窗：
 * 不跳转进入完整记账 App，直接在当前页面上方弹起输入卡片，提交后立刻上传并删除岛通知。
 */
class QuickPurposeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val clientEventId = intent.getStringExtra(LedgerNotificationHelper.EXTRA_CLIENT_EVENT_ID)
        val notifId = intent.getIntExtra(
            LedgerNotificationHelper.EXTRA_NOTIFICATION_ID,
            clientEventId?.let { LedgerNotificationHelper.notificationIdFor(it) } ?: -1
        )
        if (clientEventId.isNullOrBlank()) {
            finish()
            return
        }

        val db = LedgerDbHelper.getInstance(applicationContext)
        val prefs = Prefs(applicationContext)
        val tx = db.findByClientEventId(clientEventId)
        if (tx == null || tx.isDeleted) {
            if (notifId > 0) LedgerNotificationHelper.cancelNotificationById(applicationContext, notifId)
            finish()
            return
        }

        setContent {
            AutoLedgerTheme(themeMode = prefs.themeMode, accentTheme = prefs.accentTheme) {
                QuickPurposeSheet(
                    title = "¥${tx.formattedAmount()} · ${tx.merchant.ifBlank { tx.paymentMethod }}",
                    initialPurpose = tx.purpose,
                    onSave = { purpose ->
                        if (purpose.isNotBlank()) {
                            db.updatePurposeByUser(clientEventId, purpose)
                        } else {
                            db.confirmTransaction(clientEventId)
                        }
                        if (notifId > 0) {
                            LedgerNotificationHelper.cancelNotificationById(applicationContext, notifId)
                        }
                        SyncWorker.syncImmediateOrEnqueue(applicationContext, clientEventId)
                        finish()
                    },
                    onConfirmDirect = {
                        db.confirmTransaction(clientEventId)
                        if (notifId > 0) {
                            LedgerNotificationHelper.cancelNotificationById(applicationContext, notifId)
                        }
                        SyncWorker.syncImmediateOrEnqueue(applicationContext, clientEventId)
                        finish()
                    },
                    onUndo = {
                        db.markDeleted(clientEventId)
                        if (notifId > 0) {
                            LedgerNotificationHelper.cancelNotificationById(applicationContext, notifId)
                        }
                        SyncWorker.syncImmediateOrEnqueue(applicationContext, clientEventId)
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickPurposeSheet(
    title: String,
    initialPurpose: String,
    onSave: (String) -> Unit,
    onConfirmDirect: () -> Unit,
    onUndo: () -> Unit,
    onDismiss: () -> Unit
) {
    val sem = LocalLedgerColors.current
    var text by remember { mutableStateOf(initialPurpose) }
    val focusRequester = remember { FocusRequester() }
    val quickTags = remember { listOf("早餐", "午餐", "晚餐", "咖啡奶茶", "日用采购", "交通打车", "网购", "聚餐请客") }

    LaunchedEffect(Unit) {
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Card(
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            colors = CardDefaults.cardColors(containerColor = sem.cardBg),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(sem.cardBg)
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = sem.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onUndo) {
                        Text(
                            "误记撤销",
                            color = sem.dangerText,
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("输入花销目的（提交后上传并删岛）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    quickTags.forEach { tag ->
                        FilterChip(
                            selected = text == tag,
                            onClick = { text = tag },
                            label = { Text(tag, fontSize = 12.sp, maxLines = 1, softWrap = false) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onConfirmDirect,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("确认原目的入账", fontSize = 13.sp, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = { onSave(text.trim()) },
                        modifier = Modifier.weight(1.2f)
                    ) {
                        Text("保存并入账", fontSize = 13.sp, maxLines = 1, softWrap = false)
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
