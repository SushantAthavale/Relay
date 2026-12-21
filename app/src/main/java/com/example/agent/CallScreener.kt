package com.example.agent

import android.telecom.Call
import android.telecom.CallScreeningService

class CallScreener : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val store = Store(this)
        val number = details.handle?.schemeSpecificPart

        // Screen only when asked, at a saved place or riding, and caller is not allowlisted.
        // Numbers saved in contacts ring through, and known spam is dropped even outside a zone.
        // Any failure falls back to letting the call ring normally.
        val spam = number != null && store.isSpam(number) && !store.isAllowed(number)
        val screen = try {
            number != null && (spam || (store.agentCalls && (store.atPlace || store.riding))) &&
                !store.isAllowed(number) && (spam || ContactNames.nameFor(this, number) == null)
        } catch (e: Exception) {
            false
        }
        if (!screen || number == null) {
            respondToCall(details, CallResponse.Builder().build())
            return
        }

        try {
            // At place / riding + not allowlisted: reject silently.
            respondToCall(details, CallResponse.Builder()
                .setDisallowCall(true).setRejectCall(true).setSkipNotification(true).build())
        } catch (e: Exception) {
            runCatching { respondToCall(details, CallResponse.Builder().build()) }
            return
        }
        try {
            if (spam) {
                // Known spam: reject silently and never text them back.
                store.log(number, "screened", label = "spam")
                return
            }
            val riding = store.riding
            val place = if (riding || store.locationManual) null
                else store.places().firstOrNull { it.enabled && it.id in store.activePlaceIds }
            // Riding always behaves like "both"; at a place, the place's own reply mode wins.
            val mode = if (riding) Place.MODE_BOTH else place?.replyMode ?: Place.MODE_BOTH
            val msg = if (riding) store.replyTemplate(true)
                else place?.customReply?.takeIf { it.isNotBlank() } ?: store.replyTemplate(false)
            val send = mode != Place.MODE_REPLY
            store.log(number, "screened", text = if (send) msg else "", label = mode)
            if (send) {
                // Fire-and-forget: "sent" is logged by SmsSentReceiver when the radio confirms.
                Sims.send(this, number, msg, store.simSubId)
            }
        } catch (_: Exception) {
        }
    }
}
