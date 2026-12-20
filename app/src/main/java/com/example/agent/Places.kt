package com.example.agent

/** A saved place where calls get screened (home, office, college, or custom). */
data class Place(
    val id: String,
    val label: String,
    val type: String,          // home | office | college | other
    val lat: Double,
    val lng: Double,
    val radius: Float = DEFAULT_RADIUS,
    val enabled: Boolean = true,
    val auto: Boolean = false,
    val replyMode: String = MODE_BOTH,
    val customReply: String = ""   // per-place auto-reply; blank = use the office message
) {
    companion object {
        const val MIN_RADIUS = 50f
        const val MAX_RADIUS = 1000f
        const val RADIUS_STEP = 10f
        const val DEFAULT_RADIUS = 100f

        // What the agent does when a call is screened here.
        const val MODE_REPLY = "reply"   // reject quietly; alert only on important replies
        const val MODE_AUTO = "auto"     // auto-reply; replies saved silently
        const val MODE_BOTH = "both"     // auto-reply + alert on important replies
        val REPLY_MODES = listOf(MODE_REPLY, MODE_AUTO, MODE_BOTH)

        val TYPES = listOf("home", "office", "college", "other")
        fun typeLabel(type: String) = when (type) {
            "home" -> "Home"
            "office" -> "Office"
            "college" -> "College"
            else -> "Other"
        }
        fun replyModeLabel(mode: String) = when (mode) {
            MODE_REPLY -> "Replies only"
            MODE_AUTO -> "Auto-reply"
            else -> "Both"
        }
        fun replyModeDesc(mode: String) = when (mode) {
            MODE_REPLY -> "Reject quietly. You're alerted only if the caller sends an important reply."
            MODE_AUTO -> "Reject and text your auto-reply. Their replies are saved without notifications."
            else -> "Send your auto-reply and alert you when the caller sends an important reply."
        }
        fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val r = 6371000.0
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lng2 - lng1)
            val h = Math.sin(dp / 2) * Math.sin(dp / 2) +
                Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2)
            return 2 * r * Math.asin(Math.sqrt(h))
        }
    }
}
