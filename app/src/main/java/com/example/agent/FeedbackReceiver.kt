package com.example.agent

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles the "Important / Not important / Spam" buttons: stores the user's label as a training example. */
class FeedbackReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val text = i.getStringExtra("text") ?: return
        val label = i.getStringExtra("label") ?: return
        val store = Store(c)
        store.addExample(text, label)
        // Spam also blocks that caller's future calls (silently, no auto-reply).
        i.getStringExtra("number")?.let { if (label == "spam") store.markSpam(it) }
        c.getSystemService(NotificationManager::class.java).cancel(i.getIntExtra("id", 0))
    }
}
