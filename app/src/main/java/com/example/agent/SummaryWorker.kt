package com.example.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.app.NotificationCompat
import androidx.work.*
import org.json.JSONArray
import java.util.Calendar
import java.util.concurrent.TimeUnit

object Notifier {
    const val CH_SCREENED = "screened"
    const val CH_REPLIES = "replies"
    const val CH_SUMMARY = "summary"
    private const val ACCENT = 0xFF3B82F6.toInt()

    private fun channel(c: Context, id: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val name = when (id) {
            CH_SCREENED -> "Screened calls"
            CH_REPLIES -> "Replies"
            else -> "Daily summary"
        }
        nm.createNotificationChannel(NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(false)   // we control the pattern ourselves via Vibrate.important()
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }

    /** Posts a notification. If [feedbackText] is set, adds buttons that teach the classifier. */
    fun post(
        c: Context,
        channelId: String,
        title: String,
        text: String,
        big: String = text,
        subtext: String? = null,
        smallIcon: Int = R.drawable.ic_messages,
        avatarName: String? = null,
        tabId: Int = R.id.nav_home,
        feedbackText: String? = null,
        feedbackNumber: String? = null,
        category: String? = null
    ): Int {
        channel(c, channelId)
        val nm = c.getSystemService(NotificationManager::class.java)
        val id = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
        val open = Intent(c, MainActivity::class.java)
            .putExtra("tab", tabId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(c, channelId)
            .setSmallIcon(smallIcon)
            .setColor(ACCENT)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            .setContentIntent(content)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            // Keep caller numbers and message text off the lock screen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(c, channelId)
                    .setSmallIcon(smallIcon)
                    .setContentTitle("Relay")
                    .setContentText("New notification")
                    .build()
            )
        if (subtext != null) b.setSubText(subtext)
        if (category != null) b.setCategory(category)
        if (avatarName != null) b.setLargeIcon(avatar(avatarName))
        if (feedbackText != null) {
            b.addAction(0, "Important", action(c, id, feedbackText, "important", feedbackNumber))
            b.addAction(0, "Not important", action(c, id, feedbackText, "routine", feedbackNumber))
            b.addAction(0, "Spam", action(c, id, feedbackText, "spam", feedbackNumber))
        }
        nm.notify(id, b.build())
        return id
    }

    private fun avatar(name: String): Bitmap {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xFFE1EDFD.toInt()
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = 0xFF1D4ED8.toInt()
        paint.textSize = size * 0.46f
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        val ch = name.trim().firstOrNull()?.takeIf { it.isLetter() }?.uppercaseChar()?.toString() ?: "#"
        val fm = paint.fontMetrics
        canvas.drawText(ch, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, paint)
        return bmp
    }

    private fun action(c: Context, id: Int, text: String, label: String, number: String?): PendingIntent {
        val i = Intent(c, FeedbackReceiver::class.java)
            .putExtra("text", text).putExtra("label", label).putExtra("id", id)
        if (number != null) i.putExtra("number", number)
        return PendingIntent.getBroadcast(c, id * 31 + label.hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

class SummaryWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val store = Store(applicationContext)
        if (store.eventsTodayJson() == "[]") return Result.success()
        return try {
            val summary = generate(applicationContext)
            Notifier.post(applicationContext, Notifier.CH_SUMMARY, "Today's call summary", summary,
                smallIcon = R.drawable.ic_agent, tabId = R.id.nav_home, category = NotificationCompat.CATEGORY_STATUS)
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }

    companion object {
        /** Builds the detailed summary (LLM if reachable, otherwise a local digest). Stores it in-app. */
        fun generate(ctx: Context): String {
            val store = Store(ctx)
            val events = store.eventsTodayJson()
            val text = if (events == "[]") "No screened calls today."
                else try {
                    ClaudeClient.summarize(events).ifBlank { local(ctx, events) }
                } catch (e: Exception) { local(ctx, events) }
            store.lastSummary = text
            store.lastSummaryAt = System.currentTimeMillis()
            return text
        }

        /** Free offline digest so the end-of-day summary always works. */
        private fun local(ctx: Context, eventsJson: String): String {
            val a = JSONArray(eventsJson)
            var screened = 0; var important = 0; var routine = 0; var spam = 0
            val bullets = StringBuilder()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                when (e.optString("type")) {
                    "screened" -> screened++
                    "reply" -> when (e.optString("label")) {
                        "important" -> { important++; bullets.append("\n• ${ContactNames.display(ctx, e.optString("number"))}: ${e.optString("text")}") }
                        "spam" -> spam++
                        else -> routine++
                    }
                }
            }
            return "Screened $screened call(s) · important $important · routine $routine · spam $spam" +
                if (bullets.isNotEmpty()) "\n\nImportant:$bullets" else ""
        }

        /** Schedules a daily summary at 6 PM. */
        fun schedule(c: Context, hour: Int = 18) {
            val now = Calendar.getInstance()
            val next = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
                if (before(now)) add(Calendar.DAY_OF_YEAR, 1)
            }
            val req = PeriodicWorkRequestBuilder<SummaryWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(next.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("summary", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
