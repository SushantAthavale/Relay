package com.example.agent

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

data class Sim(val subId: Int, val label: String)

/** Small helper for dual-SIM detection, listing active SIMs and sending from a chosen SIM. */
object Sims {
    fun count(c: Context): Int = try {
        val tm = c.getSystemService(TelephonyManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) tm.activeModemCount
        else @Suppress("DEPRECATION") tm.phoneCount
    } catch (_: Exception) { 1 }

    /** Needs READ_PHONE_STATE; returns empty if not granted or unavailable. */
    fun list(c: Context): List<Sim> = try {
        val sm = c.getSystemService(SubscriptionManager::class.java)
        sm.activeSubscriptionInfoList.orEmpty().map { info ->
            val name = info.displayName?.toString()?.takeIf { it.isNotBlank() }
                ?: "SIM ${info.simSlotIndex + 1}"
            Sim(info.subscriptionId, name)
        }
    } catch (_: Exception) { emptyList() }

    fun labelFor(c: Context, subId: Int): String {
        if (subId < 0) return "Default SIM"
        return list(c).firstOrNull { it.subId == subId }?.label ?: "Default SIM"
    }

    /** Stored id if it is still active; otherwise the default SMS SIM, then the first active SIM. */
    fun resolveSubId(c: Context, preferred: Int): Int {
        val active = list(c)
        if (preferred >= 0 && active.any { it.subId == preferred }) return preferred
        if (active.isEmpty()) return preferred
        val def = try { SubscriptionManager.getDefaultSmsSubscriptionId() } catch (_: Exception) { -1 }
        if (def >= 0 && active.any { it.subId == def }) return def
        return active.first().subId
    }

    fun otherSubId(c: Context, tried: Int): Int {
        val active = list(c).filter { it.subId != tried }
        val def = try { SubscriptionManager.getDefaultSmsSubscriptionId() } catch (_: Exception) { -1 }
        return active.firstOrNull { it.subId == def }?.subId ?: active.firstOrNull()?.subId ?: -1
    }

    /** Sends immediately over the chosen SIM (with active-SIM fallback). */
    fun send(c: Context, number: String, msg: String, wantedSubId: Int, retried: Boolean = false): Boolean {
        val subId = resolveSubId(c, wantedSubId)
        return sendOn(c, number, msg, subId, retried) || run {
            val other = otherSubId(c, subId)
            !retried && other >= 0 && sendOn(c, number, msg, other, true)
        }
    }

    private val seq = java.util.concurrent.atomic.AtomicInteger()

    private fun sendOn(c: Context, number: String, msg: String, subId: Int, retried: Boolean): Boolean {
        val base = c.getSystemService(SmsManager::class.java) ?: return false
        val i = Intent(c, SmsSentReceiver::class.java)
            .putExtra("number", number).putExtra("msg", msg)
            .putExtra("tried", subId).putExtra("retried", retried)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val sent = PendingIntent.getBroadcast(c, seq.getAndIncrement(), i, flags)
        return try {
            android.util.Log.i("RelaySms", "send to $number via sub=$subId retried=$retried")
            val sms = if (subId >= 0) base.createForSubscriptionId(subId) else base
            // Multipart so emoji messages (UCS-2, 70 chars/part) send as-is; only the
            // last part carries the sent intent so the result is logged once.
            val parts = sms.divideMessage(msg)
            val intents = ArrayList<PendingIntent?>(parts.size)
            for (idx in parts.indices) intents.add(if (idx == parts.size - 1) sent else null)
            sms.sendMultipartTextMessage(number, null, parts, intents, null)
            true
        } catch (e: Exception) {
            android.util.Log.e("RelaySms", "send threw", e)
            false
        }
    }
}
