package com.example.agent

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.Connection

class CallScreener : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val store = Store(this)
        val raw = details.handle?.schemeSpecificPart
        val screening = store.agentCalls && (store.atPlace || store.riding)
        // Known blocklist callers are dropped even outside a zone; otherwise only screen
        // while at a place / riding. Allowlisted numbers and saved contacts ring through.
        val blocked = raw != null && store.isBlocked(raw) && !store.isAllowed(raw)
        val contact = raw != null && ContactNames.nameFor(this, raw) != null
        // After 2 auto-replies in 24h a persistent caller rings through so a real urgent call
        // reaches the user (unless the user has blocklisted them).
        val persistent = raw != null && !store.isBlocked(raw) &&
            store.callReplyCount(raw) >= Replies.MAX_CALL_REPLIES
        val screen = try {
            if (raw == null) screening else !persistent && (blocked || screening) && !store.isAllowed(raw) && (blocked || !contact)
        } catch (_: Exception) { false }
        AgentEyes.set(this, if (screen) AgentEyes.State.ANALYZING else AgentEyes.State.INCOMING_CALL)
        if (!screen) {
            respondToCall(details, CallResponse.Builder().build())
            // Trusted or allowlisted callers make the agent happy; everyone else just rings.
            AgentEyes.set(this, if (raw != null && (store.isAllowed(raw) || contact)) AgentEyes.State.TRUSTED else AgentEyes.State.IDLE)
            return
        }

        try {
            // Reject silently; callers who pass scoring get an auto-reply below.
            respondToCall(details, CallResponse.Builder()
                .setDisallowCall(true).setRejectCall(true).setSkipNotification(true).build())
        } catch (e: Exception) {
            runCatching { respondToCall(details, CallResponse.Builder().build()) }
            return
        }

        try {
            val verification = if (Build.VERSION.SDK_INT >= 30) details.callerNumberVerificationStatus
                else Connection.VERIFICATION_STATUS_NOT_VERIFIED
            val r = SpamDetector.evaluate(this, store, raw, verification)
            val why = r.reasons.joinToString(", ")
            when (r.verdict) {
                Verdict.SPAM_REJECT -> {
                    AgentEyes.set(this, AgentEyes.State.SPAM)
                    if (raw != null) store.markBlocked(raw)
                    store.log(raw ?: "hidden", "spam", label = why)
                }
                Verdict.QUIET_REJECT -> {
                    AgentEyes.set(this, if (r.score < 50) AgentEyes.State.LOW_CONFIDENCE else AgentEyes.State.CHECKING)
                    store.log(raw ?: "hidden", "review", label = why)
                }
                Verdict.REPLY -> {
                    if (raw == null) return
                    AgentEyes.set(this, AgentEyes.State.BLOCKED)
                    val riding = store.riding
                    val place = if (riding || store.locationManual) null
                        else store.places().firstOrNull { it.enabled && it.id in store.activePlaceIds }
                    // Riding always behaves like "both"; at a place, the place's own reply mode wins.
                    val mode = if (riding) Place.MODE_BOTH else place?.replyMode ?: Place.MODE_BOTH
                    val send = mode != Place.MODE_REPLY
                    val earlier = store.callReplyCount(raw)
                    val msg = if (!send || store.autoTextsLastHour() >= Replies.HOURLY_TEXT_LIMIT) ""
                        else when (earlier) {
                            0 -> if (riding) store.replyTemplate(true)
                                else place?.customReply?.takeIf { it.isNotBlank() } ?: store.replyTemplate(false)
                            1 -> Replies.second(store.replyLanguage)
                            else -> ""
                        }
                    store.log(raw, "screened", text = msg, label = mode)
                    if (msg.isNotEmpty()) {
                        // Fire-and-forget: "sent" is logged by SmsSentReceiver when the radio confirms.
                        Sims.send(this, raw, msg, store.simSubId)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}
