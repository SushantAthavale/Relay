package com.example.agent

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * Classifies a screened caller's SMS reply and alerts the user only when it is
 * important and the place's reply mode asks for reply alerts.
 */
class SmsWork(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val from = inputData.getString("from") ?: return Result.success()
        val body = inputData.getString("body") ?: return Result.success()
        val c = applicationContext
        val store = Store(c)
        // Callers the user marked as spam never interrupt again.
        if (store.isSpam(from)) return Result.success()
        // Cloud backend if configured, otherwise the on-device classifier.
        val label = try {
            ClaudeClient.classify(body, store.examplesJson())
        } catch (e: Exception) {
            ReplyClassifier.classify(body, store.examplesJson())
        }
        store.log(from, "reply", body, label)
        // "auto" places save replies silently; "reply"/"both" interrupt only for important ones.
        if (label != "important" || store.modeForScreened(from) == Place.MODE_AUTO) return Result.success()
        val name = ContactNames.display(c, from)
        Notifier.post(
            c, Notifier.CH_REPLIES, name, body,
            subtext = "Reply",
            smallIcon = R.drawable.ic_messages,
            avatarName = name,
            tabId = R.id.nav_messages,
            feedbackText = body,
            feedbackNumber = from,
            category = NotificationCompat.CATEGORY_MESSAGE
        )
        Vibrate.important(c)
        return Result.success()
    }
}
