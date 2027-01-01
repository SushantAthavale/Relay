package com.example.agent

import android.content.Context
import android.provider.CallLog
import android.telecom.Connection

enum class Verdict { REPLY, QUIET_REJECT, SPAM_REJECT }

data class SpamResult(val score: Int, val verdict: Verdict, val reasons: List<String>)

/**
 * Local spam scoring for unknown callers (works without Google's spam verdict).
 * Higher score = more likely spam; any hard no-reply signal forces at least QUIET_REJECT.
 */
object SpamDetector {
    fun evaluate(ctx: Context, store: Store, raw: String?, verification: Int): SpamResult {
        if (raw == null) return SpamResult(100, Verdict.SPAM_REJECT, listOf("hidden number"))
        val digits = raw.filter { it.isDigit() }
        val n = if (digits.length > 10) digits.takeLast(10) else digits

        if (store.isSafe(n)) return SpamResult(0, Verdict.REPLY, listOf("marked not spam"))
        if (store.isBlocked(n)) return SpamResult(100, Verdict.SPAM_REJECT, listOf("on blocklist"))
        if (ContactNames.nameFor(ctx, raw) != null) return SpamResult(0, Verdict.REPLY, listOf("in contacts"))

        var score = 20
        val why = mutableListOf("unknown caller")
        var noReply = false
        fun add(p: Int, r: String) { score += p; why += r }

        when {
            n.startsWith("140") -> { add(80, "140 telemarketing series"); noReply = true }
            n.startsWith("1600") -> { add(60, "1600 service series"); noReply = true }
            n.length != 10 || n[0] !in '6'..'9' -> { add(30, "not a normal mobile"); noReply = true }
        }
        if (verification == Connection.VERIFICATION_STATUS_FAILED) {
            add(40, "caller verification failed"); noReply = true
        }
        // Repeated calls from the same number, counted both from our log and the system call log
        // (so calls that arrived while away from a place still count). Any repeat stops the
        // auto-reply; the third call becomes a spam reject.
        val stats = logStats(ctx, n)
        val prior = maxOf(store.recent(n).size, stats.sameNumber)
        if (prior >= 1) { add(25, "repeated calls today"); noReply = true }
        if (prior >= 2) add(25, "persistent caller today")
        // Campaigns dialing several numbers from the same 6-digit series.
        val series = if (n.length == 10) {
            maxOf((store.recent(n.take(6)) + n).distinct().size, stats.sameSeries)
        } else 0
        if (series >= 3) { add(50, "same-series call campaign"); noReply = true }
        if (stats.weekSame >= 3) { add(30, "calling repeatedly this week"); noReply = true }
        if (stats.weekSeries >= 4) { add(35, "same-series campaign this week"); noReply = true }
        if (stats.ignored >= 2) { add(30, "you declined or missed several calls today"); noReply = true }
        // Calling a number back only trusts it when nothing else looks suspicious, so a spammer
        // you once called back cannot drop back into auto-reply.
        val called = n.length == 10 && calledBefore(ctx, n)
        if (called) {
            if (noReply || prior >= 1 || series >= 3 || stats.ignored >= 2) why += "you called this number before"
            else add(-60, "you called this number before")
        }

        val verdict = when {
            score >= 70 -> Verdict.SPAM_REJECT
            noReply || score >= 30 -> Verdict.QUIET_REJECT
            else -> Verdict.REPLY
        }
        return SpamResult(score, verdict, why)
    }

    private data class LogStats(val sameNumber: Int, val sameSeries: Int, val ignored: Int, val weekSame: Int, val weekSeries: Int)

    /** Incoming calls from the last 7 days in the system call log (works even when Relay was not screening). */
    private fun logStats(ctx: Context, n: String): LogStats {
        if (n.isEmpty()) return LogStats(0, 0, 0, 0, 0)
        val now = System.currentTimeMillis()
        val dayCutoff = now - 24 * 3600_000L
        val weekCutoff = now - 7 * 24 * 3600_000L
        var same = 0
        var ignored = 0
        var weekSame = 0
        val series = HashSet<String>()
        val weekSeries = HashSet<String>()
        try {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.DATE),
                "${CallLog.Calls.DATE} >= ?", arrayOf(weekCutoff.toString()), null
            )?.use { c ->
                while (c.moveToNext()) {
                    val k = c.getString(0)?.filter { it.isDigit() }?.takeLast(10) ?: continue
                    if (k.isEmpty()) continue
                    val type = c.getInt(1)
                    if (type == CallLog.Calls.OUTGOING_TYPE) continue
                    val date = c.getLong(3)
                    val sameSeries = n.length == 10 && k.length == 10 && k.take(6) == n.take(6)
                    if (sameSeries) {
                        weekSeries.add(k)
                        if (date >= dayCutoff) series.add(k)
                    }
                    if (k == n) {
                        weekSame++
                        if (date >= dayCutoff) {
                            same++
                            if (type == CallLog.Calls.MISSED_TYPE || type == CallLog.Calls.REJECTED_TYPE ||
                                (type == CallLog.Calls.INCOMING_TYPE && c.getLong(2) <= 0L)) ignored++
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return LogStats(same, series.size, ignored, weekSame, weekSeries.size)
    }

    private fun calledBefore(ctx: Context, n: String): Boolean = try {
        ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER),
            "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.NUMBER} LIKE ?",
            arrayOf(CallLog.Calls.OUTGOING_TYPE.toString(), "%$n"), null
        )?.use { it.moveToFirst() } ?: false
    } catch (_: Exception) { false }
}
