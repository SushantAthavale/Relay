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
        Store(c).addExample(text, label)
        c.getSystemService(NotificationManager::class.java).cancel(i.getIntExtra("id", 0))
    }
}
