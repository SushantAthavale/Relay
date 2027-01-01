package com.example.agent

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.exp
import kotlin.math.floor

/** Tiny local store: office flag, allowlist, and an event log. Swap for Room later. */
class Store(ctx: Context) {
    private val p = prefs(ctx.applicationContext)

    /** Raw encrypted preferences, used by RideLearner for its own keys. */
    fun rawPrefs(): SharedPreferences = p

    /** Name the user wants to be called by on the Home screen. */
    var userName: String
        get() = p.getString("userName", "") ?: ""
        set(v) = p.edit().putString("userName", v).apply()

    /** Ids of enabled places the user is currently inside (updated by geofence events). */
    var activePlaceIds: Set<String>
        get() = p.getStringSet("activePlaces", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("activePlaces", v.toSet()).apply()

    /** Manual override used when locationManual is true. */
    var manualAtPlace: Boolean
        get() = p.getBoolean("manualAtPlace", false)
        set(v) = p.edit().putBoolean("manualAtPlace", v).apply()

    /** True when the user overrides place detection manually instead of the geofence. */
    var locationManual: Boolean
        get() = p.getBoolean("locationManual", false)
        set(v) = p.edit().putBoolean("locationManual", v).apply()

    /** True when the user is currently at any saved place (auto geofence or manual). */
    val atPlace: Boolean
        get() = if (locationManual) manualAtPlace else activePlaceIds.isNotEmpty()

    // Legacy single-office fields, kept so existing installs migrate into the places list.
    var officeLat: Float
        get() = p.getFloat("officeLat", Float.NaN)
        set(v) = p.edit().putFloat("officeLat", v).apply()

    var officeLng: Float
        get() = p.getFloat("officeLng", Float.NaN)
        set(v) = p.edit().putFloat("officeLng", v).apply()

    // What the agent is allowed to handle (user toggles in the app).
    var agentCalls: Boolean
        get() = p.getBoolean("agentCalls", true)
        set(v) = p.edit().putBoolean("agentCalls", v).apply()
    var agentMessages: Boolean
        get() = p.getBoolean("agentMessages", true)
        set(v) = p.edit().putBoolean("agentMessages", v).apply()

    // Latest generated summary, shown in-app.
    var lastSummary: String
        get() = p.getString("lastSummary", "") ?: ""
        set(v) = p.edit().putString("lastSummary", v).apply()
    var lastSummaryTitle: String
        get() = p.getString("lastSummaryTitle", "") ?: ""
        set(v) = p.edit().putString("lastSummaryTitle", v).apply()
    var lastSummaryAt: Long
        get() = p.getLong("lastSummaryAt", 0L)
        set(v) = p.edit().putLong("lastSummaryAt", v).apply()

    /** Version we already told the user about, so each new version alerts once. */
    var updateNotifiedVersion: String
        get() = p.getString("updateNotifiedVersion", "") ?: ""
        set(v) = p.edit().putString("updateNotifiedVersion", v).apply()

    /** Blocks screenshots, screen recording and recent-apps previews of Relay. */
    var secureScreen: Boolean
        get() = p.getBoolean("secureScreen", true)
        set(v) = p.edit().putBoolean("secureScreen", v).apply()

    /** 0 = follow system, 1 = light, 2 = dark. */
    var themeMode: Int
        get() = p.getInt("themeMode", 0)
        set(v) = p.edit().putInt("themeMode", v).apply()

    /** Auto-reply sent to screened callers. Editable from the Messages tab. */
    var autoReply: String
        get() = p.getString("autoReply", DEFAULT_AUTO_REPLY)?.takeIf { it.isNotBlank() } ?: DEFAULT_AUTO_REPLY
        set(v) = p.edit().putString("autoReply", v).apply()

    /** Which SIM/subscription to send auto-replies from (-1 = phone default). */
    var simSubId: Int
        get() = p.getInt("simSubId", -1)
        set(v) = p.edit().putInt("simSubId", v).apply()

    /** True while the user is detected cycling (auto-detected, not a setting). */
    var riding: Boolean
        get() {
            if (!p.getBoolean("riding", false)) return false
            // Stale guard: if activity recognition stopped reporting, don't keep screening.
            return System.currentTimeMillis() - p.getLong("ridingAt", 0L) <= RIDING_STALE_MS
        }
        set(v) = p.edit().putBoolean("riding", v).putLong("ridingAt", System.currentTimeMillis()).apply()

    /** While now is before this time, a manual riding correction is held. */
    var ridingManualUntil: Long
        get() = p.getLong("ridingManualUntil", 0L)
        set(v) = p.edit().putLong("ridingManualUntil", v).apply()

    /** Latest live location fix (for the Live location card and Maps button). */
    var lastLocLat: Float
        get() = p.getFloat("locLat", Float.NaN)
        set(v) = p.edit().putFloat("locLat", v).apply()
    var lastLocLng: Float
        get() = p.getFloat("locLng", Float.NaN)
        set(v) = p.edit().putFloat("locLng", v).apply()
    var lastLocAcc: Float
        get() = p.getFloat("locAcc", 0f)
        set(v) = p.edit().putFloat("locAcc", v).apply()
    var lastLocAt: Long
        get() = p.getLong("locAt", 0L)
        set(v) = p.edit().putLong("locAt", v).apply()

    /** Whether to auto-detect bike rides and screen calls while riding. */
    var ridingEnabled: Boolean
        get() = p.getBoolean("ridingEnabled", true)
        set(v) = p.edit().putBoolean("ridingEnabled", v).apply()

    /** Auto-reply sent to screened callers while the user is on a bike ride. */
    var ridingReply: String
        get() = p.getString("ridingReply", DEFAULT_RIDING_REPLY)?.takeIf { it.isNotBlank() } ?: DEFAULT_RIDING_REPLY
        set(v) = p.edit().putString("ridingReply", v).apply()

    /** Language used for the auto-reply SMS: "en", "mr" or "hi". */
    var replyLanguage: String
        get() = p.getString("replyLanguage", "en") ?: "en"
        set(v) = p.edit().putString("replyLanguage", v).apply()

    /** Auto-reply template in a language; English lives in autoReply/ridingReply. */
    fun replyTemplate(riding: Boolean, lang: String = replyLanguage): String {
        if (lang == "en") return if (riding) ridingReply else autoReply
        val key = (if (riding) "ridingReply_" else "autoReply_") + lang
        val def = when {
            riding && lang == "mr" -> DEFAULT_RIDING_REPLY_MR
            riding && lang == "hi" -> DEFAULT_RIDING_REPLY_HI
            lang == "mr" -> DEFAULT_AUTO_REPLY_MR
            else -> DEFAULT_AUTO_REPLY_HI
        }
        return p.getString(key, def)?.takeIf { it.isNotBlank() } ?: def
    }

    fun setReplyTemplate(riding: Boolean, lang: String, v: String) {
        if (lang == "en") {
            if (riding) ridingReply = v else autoReply = v
        } else {
            p.edit().putString((if (riding) "ridingReply_" else "autoReply_") + lang, v).apply()
        }
    }

    /** Bike-detection confidence threshold (0-100). Tuned by user feedback. */
    var bikeThreshold: Int
        get() = p.getInt("bikeThreshold", 60)
        set(v) = p.edit().putInt("bikeThreshold", v).apply()

    /** Most recent ON_BICYCLE confidence from activity recognition (0 if unknown). */
    var lastBikeConf: Int
        get() = p.getInt("lastBikeConf", 0)
        set(v) = p.edit().putInt("lastBikeConf", v).apply()

    /** Most recent activity confidences [bike, still, walking, running, vehicle] for classifier. */
    var lastActivities: IntArray
        get() {
            val s = p.getString("lastActivities", "0,0,0,0,0") ?: "0,0,0,0,0"
            return s.split(",").map { it.toInt() }.toIntArray()
        }
        set(v) = p.edit().putString("lastActivities", v.joinToString(",")).apply()

    fun bikeExamplesJson(): String = p.getString("bikeExamples", "[]") ?: "[]"

    /** Records a geolocation sample for automatic office inference. */
    @Synchronized
    fun addLocationSample(lat: Double, lng: Double, t: Long) {
        val a = JSONArray(p.getString("locationSamples", "[]"))
        a.put(JSONObject().put("lat", lat).put("lng", lng).put("t", t))
        while (a.length() > MAX_LOCATION_SAMPLES) a.remove(0)
        p.edit().putString("locationSamples", a.toString()).apply()
    }

    /** All saved places, migrating a legacy single office on first access. */
    fun places(): List<Place> {
        if (!p.contains("places")) {
            val lat = officeLat
            val lng = officeLng
            if (lat.isNaN() || lng.isNaN()) return emptyList()
            savePlaces(listOf(Place("office", "Office", "office", lat.toDouble(), lng.toDouble())))
        }
        val a = JSONArray(p.getString("places", "[]") ?: "[]")
        val out = ArrayList<Place>(a.length())
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.add(Place(
                id = o.optString("id"),
                label = o.optString("label"),
                type = o.optString("type", "other"),
                lat = o.optDouble("lat"),
                lng = o.optDouble("lng"),
                radius = o.optDouble("radius", Place.DEFAULT_RADIUS.toDouble()).toFloat()
                    .coerceIn(Place.MIN_RADIUS, Place.MAX_RADIUS),
                enabled = o.optBoolean("enabled", true),
                auto = o.optBoolean("auto", false),
                replyMode = o.optString("replyMode", Place.MODE_BOTH)
                    .takeIf { it in Place.REPLY_MODES } ?: Place.MODE_BOTH,
                customReply = o.optString("customReply", "")
            ))
        }
        return out
    }

    @Synchronized
    fun savePlaces(list: List<Place>) {
        val a = JSONArray()
        for (pl in list) a.put(JSONObject()
            .put("id", pl.id).put("label", pl.label).put("type", pl.type)
            .put("lat", pl.lat).put("lng", pl.lng).put("radius", pl.radius.toDouble())
            .put("enabled", pl.enabled).put("auto", pl.auto).put("replyMode", pl.replyMode)
            .put("customReply", pl.customReply))
        p.edit().putString("places", a.toString()).apply()
    }

    @Synchronized
    fun upsertPlace(pl: Place) {
        val list = places().toMutableList()
        val i = list.indexOfFirst { it.id == pl.id }
        if (i >= 0) list[i] = pl else list.add(pl)
        savePlaces(list)
    }

    @Synchronized
    fun removePlace(id: String) {
        savePlaces(places().filter { it.id != id })
        if (id in activePlaceIds) activePlaceIds = activePlaceIds - id
    }

    /**
     * Infers places from location samples:
     *  - Home: the ~150 m cluster with the most night-time samples (20:00–06:00).
     *  - Office: the strongest weekday daytime cluster (Mon–Fri 9–17), excluding home.
     *  - College: a second daytime cluster >1 km from office with enough support.
     * Returns only clusters with enough samples; empty until data accumulates.
     */
    fun inferPlaces(): List<Place> {
        val a = JSONArray(p.getString("locationSamples", "[]") ?: "[]")
        if (a.length() < 3) return emptyList()

        class Bucket {
            var latSum = 0.0; var lngSum = 0.0; var n = 0; var night = 0; var day = 0
            fun avgLat() = latSum / n
            fun avgLng() = lngSum / n
        }
        val buckets = HashMap<Pair<Int, Int>, Bucket>()
        for (i in 0 until a.length()) {
            val s = a.getJSONObject(i)
            val cal = Calendar.getInstance().apply { timeInMillis = s.getLong("t") }
            val dow = cal.get(Calendar.DAY_OF_WEEK)
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val lat = s.getDouble("lat")
            val lng = s.getDouble("lng")
            val key = Pair(floor(lat / 0.0015).toInt(), floor(lng / 0.0015).toInt())
            val b = buckets.getOrPut(key) { Bucket() }
            b.latSum += lat; b.lngSum += lng; b.n++
            if (hour >= 20 || hour < 6) b.night++
            val weekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
            if (!weekend && hour in 9..17) b.day++
        }

        val out = ArrayList<Place>()
        val homeEntry = buckets.entries.maxByOrNull { it.value.night }?.takeIf { it.value.night >= 3 }
        if (homeEntry != null) {
            val b = homeEntry.value
            out.add(Place("home", "Home", "home", b.avgLat(), b.avgLng(), auto = true))
        }

        val days = buckets.entries
            .filter { it.key != homeEntry?.key && it.value.day >= 3 }
            .sortedByDescending { it.value.day }
        val top = days.firstOrNull()
        if (top != null) {
            val b = top.value
            out.add(Place("office", "Office", "office", b.avgLat(), b.avgLng(), auto = true))
            val college = days.drop(1).firstOrNull { c ->
                c.value.day >= 4 &&
                    Place.distanceMeters(b.avgLat(), b.avgLng(), c.value.avgLat(), c.value.avgLng()) > 1000.0
            }
            if (college != null) {
                val cb = college.value
                out.add(Place("college", "College", "college", cb.avgLat(), cb.avgLng(), auto = true))
            }
        }
        return out
    }

    /**
     * Learns from a user correction ("I'm riding" / "Not riding") by storing the
     * full activity feature vector and retraining the on-device classifier.
     * Falls back to threshold adjustment for compatibility.
     */
    @Synchronized
    fun trainBike(conf: Int, riding: Boolean) {
        if (conf <= 0) return
        val acts = lastActivities
        val a = JSONArray(p.getString("bikeExamples", "[]"))
        a.put(JSONObject()
            .put("bike", acts[0])
            .put("still", acts[1])
            .put("walking", acts[2])
            .put("running", acts[3])
            .put("vehicle", acts[4])
            .put("riding", riding))
        while (a.length() > MAX_BIKE_EXAMPLES) a.remove(0)
        p.edit().putString("bikeExamples", a.toString()).apply()

        retrainClassifier()

        // Keep threshold in sync as fallback / interpretability
        val t = bikeThreshold
        val next = when {
            riding && conf < t -> conf.coerceIn(30, 84)
            !riding && conf >= t -> (conf + 5).coerceIn(31, 85)
            else -> t
        }
        if (next != t) bikeThreshold = next
    }

    private fun key(n: String) = n.filter { it.isDigit() }.takeLast(10)

    fun setAllowed(nums: Set<String>) =
        p.edit().putStringSet("allowed", nums.map(::key).toSet()).apply()

    /** Contacts the user picked to always ring through (never screened). */
    @Synchronized
    fun addDirect(number: String, label: String) {
        val o = JSONObject(p.getString("direct", "{}"))
        o.put(key(number), label.ifBlank { number })
        p.edit().putString("direct", o.toString()).apply()
    }

    @Synchronized
    fun removeDirect(number: String) {
        val o = JSONObject(p.getString("direct", "{}"))
        o.remove(key(number))
        p.edit().putString("direct", o.toString()).apply()
    }

    fun directJson(): String = p.getString("direct", "{}") ?: "{}"

    fun isAllowed(n: String): Boolean {
        val k = key(n)
        val starred = p.getStringSet("allowed", emptySet()) ?: emptySet()
        return k in starred || JSONObject(p.getString("direct", "{}") ?: "{}").has(k)
    }

    /** Remember a caller as spam so future calls are dropped silently (no auto-reply). */
    @Synchronized
    fun markSpam(n: String) {
        val k = key(n)
        val spam = (p.getStringSet("spam", emptySet()) ?: emptySet()) + k
        val safe = (p.getStringSet("safe", emptySet()) ?: emptySet()) - k
        p.edit().putStringSet("spam", spam).putStringSet("safe", safe).apply()
    }

    fun isSpam(n: String): Boolean = key(n) in (p.getStringSet("spam", emptySet()) ?: emptySet())

    fun markBlocked(n: String) = markSpam(n)

    fun isBlocked(n: String): Boolean = isSpam(n)

    /** "Not spam": the caller is trusted and gets the normal auto-reply again. */
    @Synchronized
    fun markSafe(n: String) {
        val k = key(n)
        val safe = (p.getStringSet("safe", emptySet()) ?: emptySet()) + k
        val spam = (p.getStringSet("spam", emptySet()) ?: emptySet()) - k
        p.edit().putStringSet("safe", safe).putStringSet("spam", spam).apply()
    }

    fun isSafe(n: String): Boolean = key(n) in (p.getStringSet("safe", emptySet()) ?: emptySet())

    /** Numbers (10-digit keys) with call events in the last [hours] whose key starts with [prefix]. */
    fun recent(prefix: String, hours: Int = 24): List<String> {
        val a = JSONArray(p.getString("events", "[]"))
        val cutoff = System.currentTimeMillis() - hours * 3600_000L
        val out = ArrayList<String>()
        for (i in 0 until a.length()) {
            val e = a.optJSONObject(i) ?: continue
            if (e.optLong("t") <= cutoff) continue
            if (e.optString("type") !in setOf("screened", "spam", "review")) continue
            val k = key(e.optString("number"))
            if (k.isNotEmpty() && (prefix.isEmpty() || k.startsWith(prefix))) out.add(k)
        }
        return out
    }

    /** Auto-reply texts actually sent while screening this caller in the last 24h. */
    fun callReplyCount(n: String): Int {
        val a = JSONArray(p.getString("events", "[]"))
        val cutoff = System.currentTimeMillis() - 24 * 3600_000L
        val k = key(n)
        var count = 0
        for (i in 0 until a.length()) {
            val e = a.optJSONObject(i) ?: continue
            if (e.optLong("t") <= cutoff || e.optString("type") != "screened") continue
            if (e.optString("text").isNotEmpty() && key(e.optString("number")) == k) count++
        }
        return count
    }

    /** True if a thank-you reply was sent to this caller in the last 24h (max one per day). */
    fun followedUp(n: String): Boolean {
        val a = JSONArray(p.getString("events", "[]"))
        val cutoff = System.currentTimeMillis() - 24 * 3600_000L
        val k = key(n)
        for (i in 0 until a.length()) {
            val e = a.optJSONObject(i) ?: continue
            if (e.optLong("t") > cutoff && e.optString("type") == "followup" &&
                key(e.optString("number")) == k) return true
        }
        return false
    }

    /** Outgoing auto-texts (call replies + thank-yous) sent in the last hour. */
    fun autoTextsLastHour(): Int {
        val a = JSONArray(p.getString("events", "[]"))
        val cutoff = System.currentTimeMillis() - 3600_000L
        var count = 0
        for (i in 0 until a.length()) {
            val e = a.optJSONObject(i) ?: continue
            if (e.optLong("t") <= cutoff) continue
            val t = e.optString("type")
            if ((t == "screened" && e.optString("text").isNotEmpty()) || t == "followup") count++
        }
        return count
    }

    @Synchronized
    fun log(number: String, type: String, text: String = "", label: String = "") {
        val a = JSONArray(p.getString("events", "[]"))
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("number", number)
            .put("type", type).put("text", text).put("label", label))
        while (a.length() > MAX_EVENTS) a.remove(0)
        p.edit().putString("events", a.toString()).apply()
    }

    /** True if we screened this number in the last 24h (so we only classify replies to our text). */
    fun wasScreened(n: String): Boolean {
        val a = JSONArray(p.getString("events", "[]"))
        val cutoff = System.currentTimeMillis() - 24 * 3600 * 1000
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            if (e.getString("type") == "screened" && e.getLong("t") > cutoff && key(e.getString("number")) == key(n)) return true
        }
        return false
    }

    /** Reply mode recorded for the most recent screening of this caller within 24h. */
    fun modeForScreened(n: String): String {
        val a = JSONArray(p.getString("events", "[]"))
        val cutoff = System.currentTimeMillis() - 24 * 3600 * 1000
        val k = key(n)
        for (i in a.length() - 1 downTo 0) {
            val e = a.getJSONObject(i)
            if (e.optLong("t") <= cutoff) break
            if (e.optString("type") == "screened" && key(e.optString("number")) == k) {
                val m = e.optString("label")
                return if (m in Place.REPLY_MODES) m else Place.MODE_BOTH
            }
        }
        return Place.MODE_BOTH
    }

    fun eventsJson(): String = p.getString("events", "[]")!!
    fun clearEvents() = p.edit().putString("events", "[]").apply()

    /** Events logged since local midnight. */
    fun eventsTodayJson(): String {
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val a = JSONArray(p.getString("events", "[]"))
        val out = JSONArray()
        for (i in 0 until a.length()) { val e = a.getJSONObject(i); if (e.optLong("t") >= start) out.put(e) }
        return out.toString()
    }

    /** Labeled examples the user has confirmed; fed back to the model as few-shot context. */
    @Synchronized
    fun addExample(text: String, label: String) {
        val a = JSONArray(p.getString("examples", "[]"))
        a.put(JSONObject().put("text", text).put("label", label))
        while (a.length() > MAX_EXAMPLES) a.remove(0)
        p.edit().putString("examples", a.toString()).apply()
    }

    fun examplesJson(): String = p.getString("examples", "[]") ?: "[]"

    /**
     * On-device logistic regression for ride detection.
     * Features: [bike, still, walking, running, vehicle] confidences (0-100).
     * Trained incrementally from user corrections stored in bikeExamples.
     */
    private class BikeClassifier {
        private var weights = DoubleArray(6) { 0.0 } // 5 features + bias
        private var trained = false

        fun isTrained() = trained

        fun predict(feats: DoubleArray): Double {
            if (!trained) return 0.5
            var z = weights[5] // bias
            for (i in 0..4) z += weights[i] * feats[i] / 100.0
            return 1.0 / (1.0 + exp(-z))
        }

        fun train(examples: JSONArray) {
            if (examples.length() < 2) { trained = false; return }
            // Simple SGD: a few epochs over the small dataset
            val lr = 0.1
            for (epoch in 0..20) {
                for (i in 0 until examples.length()) {
                    val ex = examples.getJSONObject(i)
                    val feats = DoubleArray(5)
                    feats[0] = ex.getDouble("bike")
                    feats[1] = ex.getDouble("still")
                    feats[2] = ex.getDouble("walking")
                    feats[3] = ex.getDouble("running")
                    feats[4] = ex.getDouble("vehicle")
                    val label = if (ex.getBoolean("riding")) 1.0 else 0.0
                    val pred = predict(feats)
                    val err = label - pred
                    for (j in 0..4) weights[j] += lr * err * feats[j] / 100.0
                    weights[5] += lr * err
                }
            }
            trained = true
        }
    }

    private val classifier = BikeClassifier().also {
        runCatching { it.train(JSONArray(p.getString("bikeExamples", "[]") ?: "[]")) }
    }

    /** Predicts riding probability (0-1) from current activity confidences. */
    fun predictRiding(bike: Int, still: Int, walking: Int, running: Int, vehicle: Int): Double {
        if (!classifier.isTrained()) return if (bike >= bikeThreshold) 1.0 else 0.0
        return classifier.predict(doubleArrayOf(
            bike.toDouble(), still.toDouble(), walking.toDouble(),
            running.toDouble(), vehicle.toDouble()
        ))
    }

    /** Retrains the classifier from stored examples. */
    private fun retrainClassifier() {
        val a = JSONArray(p.getString("bikeExamples", "[]"))
        classifier.train(a)
    }

    /** Serializes vault prefs to a user-saved JSON document. */
    fun exportBackupJson(): String {
        val entries = JSONObject()
        for ((k, v) in p.all) {
            if (k == "_vault") continue
            val o = JSONObject()
            when (v) {
                is String -> { o.put("t", "s"); o.put("v", v) }
                is Boolean -> { o.put("t", "b"); o.put("v", v) }
                is Int -> { o.put("t", "i"); o.put("v", v) }
                is Long -> { o.put("t", "l"); o.put("v", v) }
                is Float -> { o.put("t", "f"); o.put("v", v.toDouble()) }
                is Set<*> -> { o.put("t", "ss"); o.put("v", JSONArray(v.mapNotNull { it as? String })) }
                else -> continue
            }
            entries.put(k, o)
        }
        return JSONObject().put("app", "Relay").put("version", 1).put("entries", entries).toString()
    }

    /** Replaces vault prefs from a backup produced by [exportBackupJson]. */
    fun restoreBackupJson(text: String) {
        val root = JSONObject(text)
        if (root.optString("app") != "Relay" || root.optInt("version", 0) != 1) {
            throw IllegalArgumentException("Not a Relay backup")
        }
        val entries = root.optJSONObject("entries") ?: root.optJSONObject("prefs") ?: throw IllegalArgumentException("No data in backup")
        val ed = p.edit().clear()
        val keys = entries.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "_vault") continue
            val o = entries.getJSONObject(k)
            val v = o.opt("v")
            when (o.optString("t")) {
                "s" -> ed.putString(k, v as? String ?: "")
                "b" -> ed.putBoolean(k, v as? Boolean ?: false)
                "i" -> ed.putInt(k, (v as? Number)?.toInt() ?: 0)
                "l" -> ed.putLong(k, (v as? Number)?.toLong() ?: 0L)
                "f" -> ed.putFloat(k, (v as? Number)?.toFloat() ?: 0f)
                "ss", "set" -> {
                    val a = v as? JSONArray ?: JSONArray()
                    val set = HashSet<String>()
                    for (i in 0 until a.length()) set.add(a.optString(i))
                    ed.putStringSet(k, set)
                }
            }
        }
        ed.putBoolean("_vault", true)
        if (!ed.commit()) throw IllegalStateException("Could not write backup")
    }

    companion object {
        /** Clears all saved Relay data and drops the cached prefs handle. */
        @Synchronized
        fun resetAll(ctx: Context) {
            val app = ctx.applicationContext
            val old = cached
            cached = null
            if (old != null) runCatching { old.edit().clear().commit() }
            runCatching { app.deleteSharedPreferences(VAULT_FILE) }
            runCatching { app.deleteSharedPreferences(LEGACY_FILE) }
            runCatching { app.deleteSharedPreferences("relay_intro") }
        }

        const val MAX_EVENTS = 500
        const val MAX_EXAMPLES = 20
        const val MAX_BIKE_EXAMPLES = 50
        const val MAX_LOCATION_SAMPLES = 300
        const val RIDING_STALE_MS = 10 * 60 * 1000L
        const val RIDING_MANUAL_HOLD_MS = 30 * 60 * 1000L
        const val MIN_PLACE_SEPARATION_M = 140.0
        const val DEFAULT_AUTO_REPLY = Replies.FIRST_EN
        const val DEFAULT_RIDING_REPLY =
            "I'm on a bike ride right now and can't talk. I'll get back to you soon."
        const val DEFAULT_AUTO_REPLY_MR = Replies.FIRST_MR
        const val DEFAULT_AUTO_REPLY_HI = Replies.FIRST_HI
        const val DEFAULT_RIDING_REPLY_MR =
            "मी सध्या बाईक चालवत आहे आणि बोलू शकत नाही. लवकरच तुमच्याशी संपर्क साधेन."
        const val DEFAULT_RIDING_REPLY_HI =
            "मैं अभी बाइक चला रहा हूँ और बात नहीं कर सकता। जल्द ही आपसे संपर्क करूँगा।"

        const val VAULT_FILE = "relay_vault"
        const val LEGACY_FILE = "agent"

        @Volatile
        private var cached: SharedPreferences? = null

        /** Keystore-encrypted prefs, created once per process. */
        private fun prefs(ctx: Context): SharedPreferences = cached ?: synchronized(this) {
            cached ?: openVault(ctx).also { cached = it }
        }

        private fun openVault(ctx: Context): SharedPreferences {
            val vault = try {
                createVault(ctx)
            } catch (_: Exception) {
                // Corrupt vault (e.g. keystore reset): start fresh instead of crashing everywhere.
                runCatching { ctx.deleteSharedPreferences(VAULT_FILE) }
                createVault(ctx)
            }
            migrateLegacy(ctx, vault)
            return vault
        }

        private fun createVault(ctx: Context): SharedPreferences {
            val masterKey = try {
                MasterKey.Builder(ctx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .setRequestStrongBoxBacked(true)
                    .build()
            } catch (_: Exception) {
                MasterKey.Builder(ctx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
            }
            return EncryptedSharedPreferences.create(
                ctx, VAULT_FILE, masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        /** One-time move of old plaintext prefs into the vault, then delete the plaintext file. */
        private fun migrateLegacy(ctx: Context, vault: SharedPreferences) {
            if (vault.getBoolean("_vault", false)) return
            val legacyFile = java.io.File(ctx.applicationInfo.dataDir, "shared_prefs/$LEGACY_FILE.xml")
            val ed = vault.edit()
            if (legacyFile.exists()) {
                val legacy = ctx.getSharedPreferences(LEGACY_FILE, Context.MODE_PRIVATE)
                for ((k, v) in legacy.all) when (v) {
                    is String -> ed.putString(k, v)
                    is Boolean -> ed.putBoolean(k, v)
                    is Float -> ed.putFloat(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Set<*> -> ed.putStringSet(k, v.mapNotNull { it as? String }.toSet())
                }
            }
            ed.putBoolean("_vault", true)
            if (ed.commit() && legacyFile.exists()) ctx.deleteSharedPreferences(LEGACY_FILE)
        }
    }
}
