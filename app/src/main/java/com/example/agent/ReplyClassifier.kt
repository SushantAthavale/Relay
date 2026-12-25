package com.example.agent

import org.json.JSONArray

/**
 * On-device reply classifier used when the cloud backend isn't configured.
 * Blends user-taught examples with urgency / spam / routine cues. Unknown texts
 * fall back to "routine" so only replies that look important interrupt the user.
 */
object ReplyClassifier {
    private val LABELS = setOf("important", "routine", "delivery", "spam")

    private val URGENT = listOf(
        "urgent", "emergency", "asap", "immediately", "important", "hospital", "accident",
        "help", "call me", "call back", "please call", "need you", "need help", "need to talk",
        "come home", "come over", "come fast", "come now", "problem", "issue", "trouble",
        "stuck", "waiting", "interview", "deadline", "cancel", "cancelled", "confirm",
        "where are you", "are you there", "you there", "can you", "could you", "please",
        "need", "come", "now", "soon"
    )
    private val SPAM = listOf(
        "loan", "loans", "credit", "winner", "prize", "lottery", "offer", "discount", "free",
        "click", "subscribe", "promo", "casino", "betting", "redeem", "insurance", "investment",
        "profit", "earn", "cash", "bonus", "emi", "policy", "pre-approved", "gift", "coupon",
        "sale", "congratulations", "congrats", "claim", "selected", "limited time", "act now",
        "money back", "win", "won", "otp", "upi", "bank", "account", "password", "pin", "link",
        "kyc", "refund", "transfer", "verify", "verification", "money", "bank details",
        "card number", "cvv"
    )
    private val DELIVERY = listOf(
        "courier", "delivery", "deliver", "delivered", "parcel", "package", "food", "shipment",
        "zomato", "swiggy", "blinkit", "dunzo", "instamart", "bigbasket", "at gate", "at the gate",
        "reception", "security", "gate"
    )
    private val ROUTINE = listOf(
        "ok", "okay", "thanks", "thank you", "thx", "noted", "fine", "later", "will call",
        "call later", "talk later", "no problem", "sure", "cool", "alright", "got it",
        "will do", "see you", "bye", "good", "yes", "hmm"
    )

    fun classify(text: String, examplesJson: String): String {
        val tokens = tokens(text)
        if (tokens.isEmpty()) return "routine"
        learned(tokens, examplesJson)?.let { return it }
        val padded = " " + tokens.joinToString(" ") + " "
        val urgent = matches(padded, tokens, URGENT)
        val spam = matches(padded, tokens, SPAM)
        val delivery = matches(padded, tokens, DELIVERY)
        val routine = matches(padded, tokens, ROUTINE)
        return when {
            spam > 0 && spam >= urgent && spam >= delivery -> "spam"
            delivery > 0 && delivery >= urgent -> "delivery"
            urgent > 0 && urgent >= routine -> "important"
            routine > 0 -> "routine"
            else -> "routine"
        }
    }

    /** Nearest stored user-labeled example wins when word overlap is high enough. */
    private fun learned(tokens: List<String>, examplesJson: String): String? {
        val arr = runCatching { JSONArray(examplesJson) }.getOrNull() ?: return null
        val mine = tokens.toSet()
        var best: String? = null
        var bestScore = 0.0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = o.optString("label")
            val other = tokens(o.optString("text")).toSet()
            if (label !in LABELS || other.isEmpty()) continue
            val inter = mine.count { it in other }
            val union = (mine.size + other.size - inter).coerceAtLeast(1)
            val score = inter.toDouble() / union
            if (score > bestScore) {
                bestScore = score
                best = label
            }
        }
        return if (bestScore >= 0.5) best else null
    }

    private fun matches(padded: String, tokens: List<String>, cues: List<String>): Int =
        cues.count { cue -> if (cue.contains(' ')) padded.contains(" $cue ") else cue in tokens }

    private fun tokens(s: String): List<String> =
        s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim().split(" ").filter { it.isNotEmpty() }
}
