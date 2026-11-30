package com.autoledger.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.autoledger.data.Prefs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            val prefs = Prefs(context)
            if (prefs.rootKeepAlive) {
                Thread {
                    RootKeepAliveHelper.ensureAccessibilityEnabledIfRooted(context)
                }.start()
            }
            SyncWorker.schedulePeriodic(context)
            SyncWorker.enqueueNow(context)
        }
    }
}
