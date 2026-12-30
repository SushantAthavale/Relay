package com.example.agent

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * Classifies a screened caller's SMS reply, blocklists spam, sends one thank-you
 * per caller per day, and alerts the user about important / delivery replies.
 */
class SmsWork(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val from = inputData.getString("from") ?: return Result.success()
        val body = inputData.getString("body") ?: return Result.success()
        val c = applicationContext
        val store = Store(c)
        // Callers the user blocked never interrupt again.
        if (store.isBlocked(from)) { AgentEyes.set(c, AgentEyes.State.IDLE); return Result.success() }
        AgentEyes.set(c, AgentEyes.State.ANALYZING)
        // Classified locally using user-taught examples and built-in cues.
        val label = ReplyClassifier.classify(body, store.examplesJson())
        store.log(from, "reply", body, label)
        // A spam reply blocklists the caller: no thank-you, no alert, no future texts.
        if (label == "spam") {
            AgentEyes.set(c, AgentEyes.State.SPAM)
            store.markBlocked(from)
            return Result.success()
        }
        val reply = Replies.followUp(store.replyLanguage, label)
        if (reply != null && !store.followedUp(from) && store.autoTextsLastHour() < Replies.HOURLY_TEXT_LIMIT) {
            if (Sims.send(c, from, reply, store.simSubId)) store.log(from, "followup", reply)
        }
        // Only important and delivery replies interrupt; "auto" places stay silent.
        if (label != "important" && label != "delivery") { AgentEyes.set(c, AgentEyes.State.IDLE); return Result.success() }
        if (store.modeForScreened(from) == Place.MODE_AUTO) { AgentEyes.set(c, AgentEyes.State.IDLE); return Result.success() }
        AgentEyes.set(c, AgentEyes.State.CONFIRM)
        val name = ContactNames.display(c, from)
        Notifier.post(
            c, Notifier.CH_REPLIES, name, body,
            subtext = if (label == "delivery") "Delivery" else "Reply",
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
