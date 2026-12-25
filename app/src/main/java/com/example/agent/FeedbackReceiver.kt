package com.example.agent

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles notification buttons: "Important / Not important / Spam" train the classifier,
 * "Spam"/"Block" blocklist the caller, "Not spam" trusts the caller again.
 */
class FeedbackReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val label = i.getStringExtra("label") ?: return
        val store = Store(c)
        val number = i.getStringExtra("number")
        when (label) {
            "not_spam" -> number?.let { store.markSafe(it) }
            "block" -> number?.let { store.markBlocked(it) }
            else -> {
                val text = i.getStringExtra("text") ?: return
                store.addExample(text, label)
                if (label == "spam") number?.let { store.markBlocked(it) }
            }
        }
        c.getSystemService(NotificationManager::class.java).cancel(i.getIntExtra("id", 0))
    }
}
