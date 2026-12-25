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
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.*
import org.json.JSONArray
import java.util.Calendar
import java.util.concurrent.TimeUnit

object Notifier {
    const val CH_SCREENED = "screened"
    const val CH_REPLIES = "replies"
    const val CH_SUMMARY = "summary"
    const val CH_UPDATES = "updates"
    private const val ACCENT = 0xFF3B82F6.toInt()

    private fun channel(c: Context, id: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val name = when (id) {
            CH_SCREENED -> "Screened calls"
            CH_REPLIES -> "Replies"
            CH_UPDATES -> "App updates"
            else -> "Daily summary"
        }
        val importance = if (id == CH_UPDATES) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_HIGH
        nm.createNotificationChannel(NotificationChannel(id, name, importance).apply {
            enableVibration(false)   // we control the pattern ourselves via Vibrate.important()
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }

    fun postUpdate(c: Context, version: String, url: String) {
        channel(c, CH_UPDATES)
        val nm = c.getSystemService(NotificationManager::class.java)
        val id = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val content = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(c, CH_UPDATES)
            .setSmallIcon(R.drawable.ic_agent)
            .setColor(ACCENT)
            .setContentTitle("Relay update available")
            .setContentText("Version $version is available. Tap to view it.")
            .setContentIntent(content)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        nm.notify(id, b.build())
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
        reviewNumber: String? = null,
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
        if (reviewNumber != null) {
            b.addAction(0, "Not spam", action(c, id, "", "not_spam", reviewNumber))
            b.addAction(0, "Block", action(c, id, "", "block", reviewNumber))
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
                smallIcon = R.drawable.ic_agent, tabId = R.id.nav_home, category = NotificationCompat.CATEGORY_STATUS,
                reviewNumber = latestReviewNumber(store))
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

        private fun latestReviewNumber(store: Store): String? {
            val a = JSONArray(store.eventsTodayJson())
            for (i in a.length() - 1 downTo 0) {
                val e = a.optJSONObject(i) ?: continue
                if (e.optString("type") == "review") {
                    val n = e.optString("number")
                    if (n.isNotBlank() && !store.isSafe(n) && !store.isBlocked(n)) return n
                }
            }
            return null
        }

        /** Free offline digest so the end-of-day summary always works. */
        private fun local(ctx: Context, eventsJson: String): String {
            val a = JSONArray(eventsJson)
            var screened = 0; var important = 0; var routine = 0; var delivery = 0
            var spamReplies = 0; var spamCalls = 0
            val bullets = StringBuilder()
            val reviews = StringBuilder()
            val store = Store(ctx)
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val who = ContactNames.display(ctx, e.optString("number"))
                when (e.optString("type")) {
                    "screened" -> screened++
                    "spam" -> spamCalls++
                    "review" -> {
                        val n = e.optString("number")
                        if (!store.isSafe(n) && !store.isBlocked(n))
                            reviews.append("\n• $who: ${e.optString("label").ifBlank { "unsure" }}")
                    }
                    "reply" -> when (e.optString("label")) {
                        "important" -> { important++; bullets.append("\n• $who: ${e.optString("text")}") }
                        "delivery" -> { delivery++; bullets.append("\n• Delivery — $who: ${e.optString("text")}") }
                        "spam" -> spamReplies++
                        else -> routine++
                    }
                }
            }
            var out = "Screened $screened call(s) · important $important · delivery $delivery · " +
                "routine $routine · spam replies $spamReplies · spam calls blocked $spamCalls"
            if (bullets.isNotEmpty()) out += "\n\nImportant:$bullets"
            if (reviews.isNotEmpty()) out += "\n\nReview (rejected, no text):$reviews"
            return out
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
