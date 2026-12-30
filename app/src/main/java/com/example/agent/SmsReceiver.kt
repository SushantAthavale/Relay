package com.example.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

/** Receives SMS and hands the work to WorkManager so the broadcast never blocks (no ANR). */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(i)
        if (msgs.isNullOrEmpty()) return
        val from = msgs[0].originatingAddress ?: return
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        val store = Store(c)
        if (!store.agentMessages) return          // user turned off SMS handling
        if (!store.wasScreened(from)) return      // ignore texts unrelated to screened calls

        AgentEyes.set(c, AgentEyes.State.LISTENING)
        val data = Data.Builder().putString("from", from).putString("body", body).build()
        WorkManager.getInstance(c).enqueue(OneTimeWorkRequestBuilder<SmsWork>().setInputData(data).build())
    }
}
