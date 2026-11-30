package com.autoledger

import android.app.Application
import com.autoledger.data.HotConfigStore
import com.autoledger.data.Prefs
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.parser.PaymentScreenParser
import com.autoledger.service.OtpArrivalWatcher
import com.autoledger.service.SmsInboxObserver
import com.autoledger.service.SyncWorker

class AutoLedgerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = Prefs(this)
        if (prefs.hotRulesJson.isNotBlank()) {
            PaymentScreenParser.applyRemoteHotRules(prefs.hotRulesJson)
            HotConfigStore.applyRemoteRulesJson(prefs.hotRulesJson)
        }
        LedgerNotificationHelper.ensureChannels(this)
        SyncWorker.schedulePeriodic(this)
        OtpArrivalWatcher.ensureRunning(this)
        SmsInboxObserver.ensureRegistered(this)
    }
}
