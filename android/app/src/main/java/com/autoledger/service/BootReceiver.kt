package com.autoledger.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.Prefs
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.widget.CourseLedgerWidgetProvider

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            val prefs = Prefs(context)
            CourseLedgerWidgetProvider.updateAllWidgets(context)
            if (prefs.rootKeepAlive) {
                Thread {
                    RootKeepAliveHelper.ensureAccessibilityEnabledIfRooted(context)
                }.start()
            }
            if (prefs.pickupLiveCapsuleEnabled) {
                Thread {
                    try {
                        val list = LedgerDbHelper.getInstance(context).listLocalPickupCodes()
                        LedgerNotificationHelper.syncPickupLiveNotification(context, list, alertOnNew = false)
                    } catch (_: Exception) {
                    }
                }.start()
            }
            SyncWorker.schedulePeriodic(context)
            SyncWorker.enqueueNow(context)
        }
    }
}
