package com.example.agent

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles the radio's sent result: logs "sent" on success, retries once on
 * another active SIM, and logs "failed" if it still fails.
 */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val number = i.getStringExtra("number") ?: return
        val msg = i.getStringExtra("msg") ?: return
        val retried = i.getBooleanExtra("retried", false)
        android.util.Log.i("RelaySms", "radio result=$resultCode for $number retried=$retried errCode=${i.getIntExtra("errorCode", 0)}")
        val store = Store(c)
        if (resultCode == Activity.RESULT_OK) {
            store.log(number, "sent", msg)
            return
        }
        if (retried) {
            store.log(number, "failed", msg)
            return
        }
        val other = Sims.otherSubId(c, i.getIntExtra("tried", -1))
        if (other < 0 || !Sims.send(c, number, msg, other, retried = true)) {
            store.log(number, "failed", msg)
        }
    }
}
