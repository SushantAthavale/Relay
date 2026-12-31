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
    const val CH_RIDES = "rides"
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
            CH_RIDES -> "Rides"
            else -> "Summaries"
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
        category: String? = null,
        shareTitle: String? = null,
        shareText: String? = null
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
        if (shareText != null) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, shareTitle ?: title)
                .putExtra(Intent.EXTRA_TEXT, shareText)
            val share = PendingIntent.getActivity(c, id, Intent.createChooser(send, "Share summary").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            b.addAction(R.drawable.ic_share, "Share", share)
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
        val app = applicationContext
        val kind = inputData.getString("kind") ?: KIND_DAILY
        return try {
            val d = generate(app, kind)
            Notifier.post(app, Notifier.CH_SUMMARY, d.title, d.preview,
                big = d.body.substringAfter("\n\n", d.body), subtext = d.period,
                smallIcon = R.drawable.ic_relay_fab, tabId = R.id.nav_home, category = NotificationCompat.CATEGORY_STATUS,
                reviewNumber = latestReviewNumber(Store(app), d.json),
                shareTitle = d.title, shareText = d.body)
            if (kind == KIND_MONTHLY) scheduleMonthly(app)
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }

    companion object {
        const val KIND_DAILY = "daily"
        const val KIND_WEEKLY = "weekly"
        const val KIND_MONTHLY = "monthly"

        data class Digest(val title: String, val period: String, val preview: String, val body: String, val json: String)

        /** Builds the digest locally from the events in [kind]'s period. Stores it in-app. */
        fun generate(ctx: Context, kind: String = KIND_DAILY): Digest {
            val store = Store(ctx)
            val now = Calendar.getInstance()
            val (from, to, title, period) = when (kind) {
                KIND_WEEKLY -> {
                    val start = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -7) }
                    val fmt = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())
                    Quad(start.timeInMillis, now.timeInMillis + 1000, "Relay Weekly Summary",
                        "Week ending ${fmt.format(now.time)}")
                }
                KIND_MONTHLY -> {
                    val end = (now.clone() as Calendar).apply {
                        set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    val start = (end.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
                    val fmt = java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault())
                    Quad(start.timeInMillis, end.timeInMillis, "Relay Monthly Summary", fmt.format(start.time))
                }
                else -> {
                    val start = (now.clone() as Calendar).apply {
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    val fmt = java.text.SimpleDateFormat("EEEE, d MMMM yyyy", java.util.Locale.getDefault())
                    Quad(start.timeInMillis, now.timeInMillis + 1000, "Relay Daily Summary", fmt.format(now.time))
                }
            }
            val events = eventsBetween(store, from, to)
            val empty = JSONArray(events).length() == 0
            val body = if (empty) "$title\n$period\n\nNo calls screened or replies sent in this period."
                else local(ctx, events, title.uppercase(), period)
            val preview = if (empty) "Quiet period \u2014 no activity"
                else {
                    var screened = 0; var spam = 0; var important = 0
                    for (i in 0 until JSONArray(events).length()) {
                        val e = JSONArray(events).getJSONObject(i)
                        when (e.optString("type")) {
                            "screened" -> screened++
                            "spam" -> spam++
                            "reply" -> if (e.optString("label") == "important") important++
                        }
                    }
                    "Screened $screened \u2022 Spam $spam \u2022 Important $important"
                }
            store.lastSummary = body
            store.lastSummaryTitle = title
            store.lastSummaryAt = System.currentTimeMillis()
            return Digest(title, period, preview, body, events)
        }

        private data class Quad(val from: Long, val to: Long, val title: String, val period: String)

        private fun eventsBetween(store: Store, from: Long, to: Long): String {
            val a = JSONArray(store.eventsJson())
            val out = JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val t = e.optLong("t")
                if (t >= from && t < to) out.put(e)
            }
            return out.toString()
        }

        private fun latestReviewNumber(store: Store, eventsJson: String): String? {
            val a = JSONArray(eventsJson)
            for (i in a.length() - 1 downTo 0) {
                val e = a.optJSONObject(i) ?: continue
                if (e.optString("type") == "review") {
                    val n = e.optString("number")
                    if (n.isNotBlank() && !store.isSafe(n) && !store.isBlocked(n)) return n
                }
            }
            return null
        }

        /** Free offline digest so scheduled summaries always work. */
        private fun local(ctx: Context, eventsJson: String, title: String, period: String): String {
            val a = JSONArray(eventsJson)
            var screened = 0; var important = 0; var routine = 0; var delivery = 0
            var spamReplies = 0; var spamCalls = 0; var autoReplies = 0
            val bullets = StringBuilder()
            val reviews = StringBuilder()
            val store = Store(ctx)
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val who = ContactNames.display(ctx, e.optString("number"))
                when (e.optString("type")) {
                    "screened" -> screened++
                    "sent" -> autoReplies++
                    "spam" -> spamCalls++
                    "review" -> {
                        val n = e.optString("number")
                        if (!store.isSafe(n) && !store.isBlocked(n))
                            reviews.append("\n\u2022 $who: ${e.optString("label").ifBlank { "unsure" }}")
                    }
                    "reply" -> when (e.optString("label")) {
                        "important" -> { important++; bullets.append("\n\u2022 $who: ${e.optString("text")}") }
                        "delivery" -> { delivery++; bullets.append("\n\u2022 Delivery \u2014 $who: ${e.optString("text")}") }
                        "spam" -> spamReplies++
                        else -> routine++
                    }
                }
            }
            val out = StringBuilder()
            out.append(title).append('\n').append(period)
            out.append("\n\nAT A GLANCE")
            out.append("\n\u2022 Calls screened: $screened")
            out.append("\n\u2022 Spam blocked: $spamCalls")
            out.append("\n\u2022 Auto-replies sent: $autoReplies")
            out.append("\n\u2022 Important replies: $important ($delivery delivery, $routine routine)")
            out.append("\n\u2022 Spam replies filtered: $spamReplies")
            if (bullets.isNotEmpty()) out.append("\n\nHIGHLIGHTS").append(bullets)
            if (reviews.isNotEmpty()) out.append("\n\nNEEDS REVIEW (rejected, no text)").append(reviews)
            return out.toString()
        }

        /** Schedules daily at 11 PM, weekly on Sunday at 10 AM, monthly on the 1st at 10 AM. */
        fun schedule(c: Context) {
            val wm = WorkManager.getInstance(c)
            wm.cancelUniqueWork("summary")
            val now = Calendar.getInstance()

            val daily = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
            }
            val dailyReq = PeriodicWorkRequestBuilder<SummaryWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(daily.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf("kind" to KIND_DAILY)).build()
            wm.enqueueUniquePeriodicWork("summary_daily", ExistingPeriodicWorkPolicy.UPDATE, dailyReq)

            val weekly = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 10); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, (Calendar.SUNDAY - get(Calendar.DAY_OF_WEEK) + 7) % 7)
                if (!after(now)) add(Calendar.DAY_OF_YEAR, 7)
            }
            val weeklyReq = PeriodicWorkRequestBuilder<SummaryWorker>(7, TimeUnit.DAYS)
                .setInitialDelay(weekly.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf("kind" to KIND_WEEKLY)).build()
            wm.enqueueUniquePeriodicWork("summary_weekly", ExistingPeriodicWorkPolicy.UPDATE, weeklyReq)

            scheduleMonthly(c)
        }

        fun scheduleMonthly(c: Context) {
            val wm = WorkManager.getInstance(c)
            val now = Calendar.getInstance()
            val target = (now.clone() as Calendar).apply {
                set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 10); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (!after(now)) add(Calendar.MONTH, 1)
            }
            val name = "summary_monthly_" + target.get(Calendar.YEAR) + "_" + (target.get(Calendar.MONTH) + 1)
            val req = OneTimeWorkRequestBuilder<SummaryWorker>()
                .setInitialDelay(target.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf("kind" to KIND_MONTHLY)).build()
            wm.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, req)
        }
    }
}
