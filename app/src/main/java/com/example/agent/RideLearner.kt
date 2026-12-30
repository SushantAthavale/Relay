package com.example.agent

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-device ride learner. Uses location fixes plus Activity Recognition as features so the
 * sensor data Android already provides can teach a small logistic model without a cloud call.
 * Raw locations are never stored; only feature numbers, plus optional ~1 km trip cells.
 */
object RideLearner {
    private const val D = 9
    private const val MAX_SAMPLES = 2000
    private const val MAX_SESSIONS = 200
    private const val AUTO_HI = 0.85
    private const val AUTO_LO = 0.10
    private const val SUSTAIN_MS = 30_000L
    private const val AUTO_EVERY_MS = 15_000L
    private const val USER_WEIGHT = 5.0
    private const val RELABEL_MS = 60_000L
    private const val MIN_TRAIN = 30
    private const val MIN_PER_CLASS = 8
    private const val RETRAIN_EVERY = 20
    private const val LR = 0.1
    private const val L2 = 0.01
    private const val EPOCHS = 30
    private const val END_GAP_MS = 120_000L
    private const val MIN_RIDE_MS = 60_000L
    private const val MIN_RIDE_M = 150.0
    private const val CTX_BETA = 0.3
    private const val MIN_SESSIONS_FOR_CTX = 10
    private const val WIN_MS = 60_000L
    private const val FIX_KEEP_MS = WIN_MS + 120_000L
    private const val MIN_ACCURACY = 50.0
    private const val THRESH = 0.6
    private const val OFF_MARGIN = 0.15
    private const val EMA_ALPHA = 0.4
    private const val ON_TICKS = 2
    private const val OFF_TICKS = 4

    data class Snapshot(
        val enabled: Boolean,
        val cells: Boolean,
        val trained: Boolean,
        val samples: Int,
        val fromYou: Int,
        val auto: Int,
        val sessions: Int,
        val accuracy: Double?,
        val evalN: Int,
        val confidence: Int,
        val status: String,
        val note: String
    )

    data class Patterns(val ready: Boolean, val ridesNeeded: Int, val text: String)

    data class SessionInfo(
        val id: Long,
        val durMs: Long,
        val distM: Double,
        val avgV: Double,
        val suggestedMode: String?
    )

    private data class GpsFix(val t: Long, val lat: Double, val lng: Double, val v: Double, val acc: Double, val bearing: Double?)
    private data class Window(val t: Long, val x: DoubleArray, val pr: Double)
    private data class Sample(val t: Long, val x: DoubleArray, val pr: Double, val y: Int, val src: String, val wt: Double)
    private data class Metrics(val n: Int, val accuracy: Double, val precision: Double?, val recall: Double?)
    private data class Model(val ok: Boolean, val w: DoubleArray, val b: Double, val mu: DoubleArray, val sd: DoubleArray, val n: Int, val eval: Metrics?, val at: Long)
    private data class Features(
        val hasG: Boolean, val sMean: Double, val sStd: Double, val sP90: Double,
        val stopRatio: Double, val hdgRate: Double, val bike: Double, val still: Double,
        val walkRun: Double, val vehicle: Double, val x: DoubleArray
    )

    private class Session(
        val id: Long, var s: Long, var e: Long, var dist: Double = 0.0,
        var vSum: Double = 0.0, var vN: Int = 0, var vMax: Double = 0.0, var mov: Int = 0,
        var cSum: Double = 0.0, var wN: Int = 0,
        var aLat: Double? = null, var aLng: Double? = null, var bLat: Double? = null, var bLng: Double? = null,
        var mode: String? = null, var confirmed: Boolean? = null
    )

    private var loaded = false
    private var enabled = false
    private var cells = false
    private val samples = ArrayList<Sample>()
    private val sessions = ArrayList<Session>()
    private var model: Model? = null
    private var active: Session? = null
    private var lastSessionFix: GpsFix? = null
    private val fixes = ArrayDeque<GpsFix>()
    private var lastWindow: Window? = null
    private var lastAuto = 0L
    private var hiSince = 0L
    private var loSince = 0L
    private var sinceTrain = 0
    private var ema: Double? = null
    private var onC = 0
    private var offC = 0
    private var conf = 0.0
    private var status = "no-sensor-data"
    private var note = ""

    private fun sp(ctx: Context) = Store(ctx).rawPrefs()

    @Synchronized
    private fun ensure(ctx: Context) {
        if (loaded) return
        val p = sp(ctx)
        enabled = p.getBoolean("rl_enabled", false)
        cells = p.getBoolean("rl_cells", false)
        conf = p.getFloat("rl_conf", 0f).toDouble()
        status = p.getString("rl_status", "no-sensor-data") ?: "no-sensor-data"
        note = p.getString("rl_note", "") ?: ""
        onC = p.getInt("rl_on_c", 0)
        offC = p.getInt("rl_off_c", 0)
        ema = if (p.contains("rl_ema")) p.getFloat("rl_ema", 0f).toDouble() else null
        samples.clear()
        runCatching {
            val a = JSONArray(p.getString("rl_samples", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val xa = o.optJSONArray("x") ?: continue
                val x = DoubleArray(D) { j -> xa.optDouble(j, 0.0) }
                samples.add(Sample(o.optLong("t"), x, o.optDouble("pr"), o.optInt("y"), o.optString("src", "auto"), o.optDouble("wt", 1.0)))
            }
        }
        sessions.clear()
        runCatching {
            val a = JSONArray(p.getString("rl_sessions", "[]") ?: "[]")
            for (i in 0 until a.length()) sessions.add(sessionFromJson(a.getJSONObject(i)))
        }
        var cleaned = false
        for (s in sessions) {
            val before = listOf(s.aLat, s.aLng, s.bLat, s.bLng)
            sanitizeCells(s)
            if (listOf(s.aLat, s.aLng, s.bLat, s.bLng) != before) cleaned = true
        }
        if (cleaned) saveSessions(ctx)
        model = runCatching { p.getString("rl_model", null)?.let { modelFromJson(JSONObject(it)) } }.getOrNull()
        active = runCatching { p.getString("rl_active", null)?.let { sessionFromJson(JSONObject(it)) } }.getOrNull()?.also { s ->
            val before = listOf(s.aLat, s.aLng, s.bLat, s.bLng)
            sanitizeCells(s)
            if (listOf(s.aLat, s.aLng, s.bLat, s.bLng) != before) saveActive(ctx)
        }
        lastWindow = runCatching {
            p.getString("rl_last_w", null)?.let {
                val o = JSONObject(it)
                val xa = o.getJSONArray("x")
                Window(o.getLong("t"), DoubleArray(D) { j -> xa.optDouble(j, 0.0) }, o.getDouble("pr"))
            }
        }.getOrNull()
        loaded = true
    }

    @Synchronized
    fun clearMemory() {
        loaded = false
        enabled = false
        cells = false
        samples.clear()
        sessions.clear()
        model = null
        active = null
        lastSessionFix = null
        fixes.clear()
        lastWindow = null
        lastAuto = 0L
        hiSince = 0L
        loSince = 0L
        sinceTrain = 0
        ema = null
        onC = 0
        offC = 0
        conf = 0.0
        status = "no-sensor-data"
        note = ""
    }

    @Synchronized
    fun isEnabled(ctx: Context): Boolean { ensure(ctx); return enabled }

    @Synchronized
    fun setEnabled(ctx: Context, v: Boolean) {
        ensure(ctx)
        enabled = v
        sp(ctx).edit().putBoolean("rl_enabled", v).apply()
        if (!v) clearActive(ctx)
    }

    @Synchronized
    fun cellsEnabled(ctx: Context): Boolean { ensure(ctx); return cells }

    @Synchronized
    fun setCells(ctx: Context, v: Boolean) {
        ensure(ctx)
        cells = v
        sp(ctx).edit().putBoolean("rl_cells", v).apply()
        if (!v) {
            for (s in sessions) clearCells(s)
            active?.let { clearCells(it); saveActive(ctx) }
            saveSessions(ctx)
        }
    }

    @Synchronized
    fun clearAll(ctx: Context) {
        ensure(ctx)
        samples.clear()
        sessions.clear()
        model = null
        active = null
        lastSessionFix = null
        lastWindow = null
        sinceTrain = 0
        hiSince = 0L
        loSince = 0L
        lastAuto = 0L
        note = ""
        ema = null
        onC = 0
        offC = 0
        conf = 0.0
        status = "no-sensor-data"
        fixes.clear()
        sp(ctx).edit()
            .remove("rl_samples").remove("rl_sessions").remove("rl_model").remove("rl_active")
            .remove("rl_last_w").remove("rl_ema").remove("rl_conf").remove("rl_on_c").remove("rl_off_c")
            .remove("rl_status").putString("rl_note", "").apply()
    }

    /** Feeds a fresh GPS fix into the learner and runs detection. */
    @Synchronized
    fun onLocationFix(ctx: Context, loc: Location, acc: Double, now: Long = System.currentTimeMillis()) {
        ensure(ctx)
        val store = Store(ctx)
        if (!store.ridingEnabled || !Riding.hasPermission(ctx) || acc > MIN_ACCURACY) return
        if (loc.time > 0 && now - loc.time > 5 * 60_000L) return
        if (fixes.isNotEmpty() && now - fixes.last().t < 5_000L) return

        val lat = loc.latitude
        val lng = loc.longitude
        val prev = fixes.lastOrNull()
        val declared = if (loc.hasSpeed()) loc.speed.toDouble() else null
        val dist = if (prev != null && now > prev.t) Place.distanceMeters(prev.lat, prev.lng, lat, lng) else 0.0
        val secs = if (prev != null && now > prev.t) (now - prev.t) / 1000.0 else 0.0
        val computed = if (secs > 0 && dist >= acc) dist / secs else 0.0
        val v = when {
            declared != null && declared > 0.1 -> declared
            computed > 0.0 -> maxOf(declared ?: 0.0, computed)
            declared != null -> declared
            else -> 0.0
        }.coerceAtLeast(0.0)
        val bearing = when {
            loc.hasBearing() -> loc.bearing.toDouble()
            prev != null && dist > acc -> bearingBetween(prev.lat, prev.lng, lat, lng)
            else -> null
        }
        val fix = GpsFix(now, lat, lng, v, acc, bearing)
        fixes.addLast(fix)
        while (fixes.isNotEmpty() && fixes.first().t < now - FIX_KEEP_MS) fixes.removeFirst()

        if (enabled && active != null) {
            val s = active!!
            val prevFix = lastSessionFix
            if (prevFix != null && now > prevFix.t && now - prevFix.t <= 60_000L) {
                val d = Place.distanceMeters(prevFix.lat, prevFix.lng, lat, lng)
                if (d >= acc) s.dist += d
            }
            if (cells) {
                if (s.aLat == null) { s.aLat = cell(lat); s.aLng = cell(lng) }
                s.bLat = cell(lat); s.bLng = cell(lng)
            }
            s.vSum += v; s.vN++; if (v > 1.0) s.mov++; s.vMax = maxOf(s.vMax, v)
            lastSessionFix = fix
            saveActive(ctx)
        }
        evaluate(ctx, now)
    }

    /** Feeds Activity Recognition probabilities ([bike, still, walking, running, vehicle]) into detection. */
    @Synchronized
    fun onActivity(ctx: Context, acts: IntArray, now: Long = System.currentTimeMillis()) {
        ensure(ctx)
        val store = Store(ctx)
        store.lastActivities = acts
        store.lastBikeConf = acts.getOrElse(0) { 0 }
        if (!store.ridingEnabled || !Riding.hasPermission(ctx)) return
        evaluate(ctx, now)
    }

    @Synchronized
    private fun evaluate(ctx: Context, now: Long) {
        val store = Store(ctx)
        if (!store.ridingEnabled || !Riding.hasPermission(ctx)) {
            if (store.riding) { store.riding = false; LocationTracker.notify(ctx) }
            status = "stopped"
            saveTransient(ctx)
            return
        }
        val acts = store.lastActivities
        val f = features(acts, now)
        val pivot = pivot()
        val prior = prior(f, pivot)
        val adjust = if (enabled) {
            (model?.takeIf { it.ok }?.let { dot(it.w, std(it, f.x)) + it.b } ?: 0.0) + ctxAdj(now)
        } else 0.0
        val p = sig(logit(prior) + adjust)
        lastWindow = Window(now, f.x, prior)
        saveLastWindow(ctx)
        ema = ema?.let { EMA_ALPHA * p + (1 - EMA_ALPHA) * it } ?: p
        conf = ema ?: p
        status = when {
            acts.all { it <= 0 } && !f.hasG -> "no-sensor-data"
            !f.hasG -> "no-gps (motion only)"
            else -> "ok"
        }

        val was = store.riding
        val manual = now < store.ridingManualUntil
        var next = was
        if (!manual) {
            if (conf >= THRESH) {
                onC++; offC = 0
                if (onC >= ON_TICKS) next = true
            } else if (conf < THRESH - OFF_MARGIN) {
                offC++; onC = 0
                if (offC >= OFF_TICKS) next = false
            } else {
                onC = 0; offC = 0
            }
        }
        store.riding = next

        if (enabled) {
            autoLabels(ctx, now, f, prior, conf)
            if (next) {
                if (active == null) {
                    active = Session(id = now, s = now, e = now)
                    lastSessionFix = fixes.lastOrNull()
                    saveActive(ctx)
                }
                active?.let { s -> s.e = now; s.cSum += conf; s.wN++; saveActive(ctx) }
            } else if (active != null && now - active!!.e > END_GAP_MS) {
                finishSession(ctx, now)
            }
        }
        saveTransient(ctx)
        if (was != next) LocationTracker.notify(ctx)
    }

    private fun features(acts: IntArray, now: Long): Features {
        val cut = now - WIN_MS
        while (fixes.isNotEmpty() && fixes.first().t < cut) fixes.removeFirst()
        val list = fixes.toList()
        val sp = list.map { it.v }
        val hasG = sp.size >= 2
        val sMean = if (hasG) sp.average() else 0.0
        val sStd = if (hasG) sqrt(sp.sumOf { (it - sMean) * (it - sMean) } / sp.size) else 0.0
        val sorted = sp.sorted()
        val sP90 = if (hasG) sorted[(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)] else 0.0
        val stopRatio = if (hasG) sp.count { it < 0.5 }.toDouble() / sp.size else 1.0
        var turn = 0.0
        var tn = 0
        for (i in 1 until list.size) {
            val a = list[i - 1]
            val b = list[i]
            val dt = (b.t - a.t) / 1000.0
            if (dt > 0 && b.v > 1.0 && a.bearing != null && b.bearing != null) {
                var d = abs(b.bearing - a.bearing) % 360.0
                if (d > 180.0) d = 360.0 - d
                turn += d / dt; tn++
            }
        }
        val hdgRate = if (tn > 0) turn / tn else 0.0
        val bike = acts.getOrElse(0) { 0 }.coerceIn(0, 100) / 100.0
        val still = acts.getOrElse(1) { 0 }.coerceIn(0, 100) / 100.0
        val walkRun = (acts.getOrElse(2) { 0 } + acts.getOrElse(3) { 0 }).coerceIn(0, 100) / 100.0
        val vehicle = acts.getOrElse(4) { 0 }.coerceIn(0, 100) / 100.0
        val x = doubleArrayOf(
            sMean / 10.0, sStd / 5.0, sP90 / 12.0, stopRatio, hdgRate / 30.0,
            bike, still, walkRun, vehicle
        )
        return Features(hasG, sMean, sStd, sP90, stopRatio, hdgRate, bike, still, walkRun, vehicle, x)
    }

    private fun prior(f: Features, pivot: Double): Double {
        val pAct = sig((f.bike * 100.0 - 50.0) / 15.0)
        val pGps = if (f.hasG) sig((f.sMean - pivot) * 1.1) else null
        return when {
            pGps != null && f.bike >= 0.2 -> sig(0.7 * logit(pGps) + 0.8 * logit(pAct))
            pGps != null -> pGps
            else -> pAct
        }
    }

    private fun autoLabels(ctx: Context, now: Long, f: Features, prior: Double, conf: Double) {
        if (!f.hasG) { hiSince = 0L; loSince = 0L; return }
        if (conf >= AUTO_HI) {
            if (hiSince == 0L) hiSince = now
            loSince = 0L
        } else if (conf <= AUTO_LO && f.sMean < 2.0) {
            if (loSince == 0L) loSince = now
            hiSince = 0L
        } else {
            hiSince = 0L; loSince = 0L
        }
        if (now - lastAuto >= AUTO_EVERY_MS) {
            val y = when {
                hiSince > 0L && now - hiSince >= SUSTAIN_MS -> 1
                loSince > 0L && now - loSince >= SUSTAIN_MS -> 0
                else -> -1
            }
            if (y >= 0) {
                lastAuto = now
                addSample(ctx, Sample(now, f.x, round4(prior), y, "auto", 1.0))
            }
        }
    }

    private fun ctxAdj(now: Long): Double {
        if (sessions.size < MIN_SESSIONS_FOR_CTX) return 0.0
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val idx = (cal.get(Calendar.DAY_OF_WEEK) - 1) * 24 + cal.get(Calendar.HOUR_OF_DAY)
        val counts = IntArray(168)
        for (s in sessions) {
            val c = Calendar.getInstance().apply { timeInMillis = s.s }
            counts[(c.get(Calendar.DAY_OF_WEEK) - 1) * 24 + c.get(Calendar.HOUR_OF_DAY)]++
        }
        val r = ((counts[idx] + 1.0) / (sessions.size + 168.0)) * 168.0
        return clamp(CTX_BETA * ln(r), -1.0, 1.0)
    }

    private fun pivot(): Double {
        if (!enabled || sessions.size < MIN_SESSIONS_FOR_CTX) return 4.0
        val v = sessions.map { it.vSum / maxOf(1, it.vN) }.sorted()
        return clamp(0.6 * v[(v.size * 0.1).toInt().coerceAtMost(v.size - 1)], 2.5, 5.0)
    }

    @Synchronized
    fun label(ctx: Context, riding: Boolean, now: Long = System.currentTimeMillis()) {
        ensure(ctx)
        val store = Store(ctx)
        store.riding = riding
        store.ridingManualUntil = now + Store.RIDING_MANUAL_HOLD_MS
        if (!enabled) {
            note = "Learning is off. Turn on Learn from my rides to store corrections."
            saveTransient(ctx)
            LocationTracker.notify(ctx)
            return
        }
        val w = lastWindow
        val changed = relabel(ctx, now - RELABEL_MS, now, if (riding) 1 else 0)
        when {
            w != null -> {
                addSample(ctx, Sample(now, w.x, w.pr, if (riding) 1 else 0, "user", USER_WEIGHT))
                note = ""
                train(ctx)
            }
            changed > 0 -> {
                note = ""
                train(ctx)
            }
            else -> note = "No sensor data yet. Your tap still switches the state, but nothing could be learned."
        }
        ema = if (riding) maxOf(ema ?: 0.0, THRESH) else minOf(ema ?: 1.0, THRESH - 0.2)
        conf = ema ?: 0.0
        onC = 0; offC = 0
        saveTransient(ctx)
        LocationTracker.notify(ctx)
    }

    private fun relabel(ctx: Context, from: Long, to: Long, y: Int): Int {
        var c = 0
        for (i in samples.indices) {
            val s = samples[i]
            if (s.t in from..to) {
                samples[i] = s.copy(y = y, src = "user", wt = USER_WEIGHT)
                c++
            }
        }
        if (c > 0) saveSamples(ctx)
        return c
    }

    private fun addSample(ctx: Context, s: Sample) {
        samples.add(s)
        while (samples.size > MAX_SAMPLES) {
            val i = samples.indexOfFirst { it.src == "auto" }
            samples.removeAt(if (i >= 0) i else 0)
        }
        saveSamples(ctx)
        sinceTrain++
        if (sinceTrain >= RETRAIN_EVERY) train(ctx)
    }

    private fun train(ctx: Context) {
        val m = fitAll(samples)
        model = if (m.ok) m else (model?.copy(ok = false) ?: m)
        saveModel(ctx)
        sinceTrain = 0
    }

    private fun fitAll(ds: List<Sample>): Model {
        val n1 = ds.count { it.y == 1 }
        if (ds.size < MIN_TRAIN || n1 < MIN_PER_CLASS || ds.size - n1 < MIN_PER_CLASS) {
            return Model(false, DoubleArray(D), 0.0, DoubleArray(D), DoubleArray(D) { 1.0 }, ds.size, null, 0L)
        }
        val mu = DoubleArray(D)
        val varSum = DoubleArray(D)
        for (s in ds) for (i in 0 until D) mu[i] += s.x[i] / ds.size
        for (s in ds) for (i in 0 until D) varSum[i] += (s.x[i] - mu[i]) * (s.x[i] - mu[i]) / ds.size
        val sd = DoubleArray(D) { sqrt(varSum[it]).let { v -> if (v == 0.0) 1.0 else v } }

        var ev: Metrics? = null
        if (ds.size >= 50) {
            val cut = floor(ds.size * 0.8).toInt()
            val te = ds.subList(cut, ds.size)
            if (te.any { it.y == 1 } && te.any { it.y == 0 }) {
                val f = fit(ds.subList(0, cut), mu, sd)
                ev = metrics(te, Model(true, f.first, f.second, mu, sd, ds.size, null, 0L))
            }
        }
        val f = fit(ds, mu, sd)
        return Model(true, f.first, f.second, mu, sd, ds.size, ev, System.currentTimeMillis())
    }

    private fun fit(set: List<Sample>, mu: DoubleArray, sd: DoubleArray): Pair<DoubleArray, Double> {
        val w = DoubleArray(D)
        var b = 0.0
        val n1 = set.count { it.y == 1 }
        val n0 = set.size - n1
        val c1 = set.size / (2.0 * maxOf(1, n1))
        val c0 = set.size / (2.0 * maxOf(1, n0))
        for (e in 0 until EPOCHS) {
            for (s in set) {
                val xs = DoubleArray(D) { i -> (s.x[i] - mu[i]) / sd[i] }
                val p = sig(logit(s.pr) + dot(w, xs) + b)
                val g = (s.y - p) * (if (s.y == 1) c1 else c0) * s.wt
                for (i in 0 until D) w[i] = clamp(w[i] + LR * (g * xs[i] - L2 * w[i]), -4.0, 4.0)
                b = clamp(b + LR * g, -4.0, 4.0)
            }
        }
        return w to b
    }

    private fun metrics(set: List<Sample>, m: Model): Metrics {
        var tp = 0; var fp = 0; var tn = 0; var fn = 0
        for (s in set) {
            val pred = score(m, s.x, s.pr) >= 0.5
            if (pred && s.y == 1) tp++ else if (pred && s.y == 0) fp++
            else if (!pred && s.y == 0) tn++ else fn++
        }
        val n = tp + fp + tn + fn
        return Metrics(
            n,
            if (n > 0) (tp + tn).toDouble() / n else 0.0,
            if (tp + fp > 0) tp.toDouble() / (tp + fp) else null,
            if (tp + fn > 0) tp.toDouble() / (tp + fn) else null
        )
    }

    private fun score(m: Model, x: DoubleArray, pr: Double): Double = sig(logit(pr) + dot(m.w, std(m, x)) + m.b)

    private fun std(m: Model, x: DoubleArray): DoubleArray = DoubleArray(D) { i -> (x[i] - m.mu[i]) / m.sd[i] }

    private fun finishSession(ctx: Context, now: Long) {
        val s = active ?: return
        active = null
        lastSessionFix = null
        clearActive(ctx)
        val dur = s.e - s.s
        if (dur < MIN_RIDE_MS || s.dist < MIN_RIDE_M) return
        sanitizeCells(s)
        s.confirmed = null
        sessions.add(s)
        while (sessions.size > MAX_SESSIONS) sessions.removeAt(0)
        saveSessions(ctx)
        val avgV = s.vSum / maxOf(1, s.vN)
        val mins = (dur / 60000.0).roundToInt()
        val km = s.dist / 1000.0
        Notifier.post(
            ctx, Notifier.CH_RIDES, "Trip finished",
            "$mins min, ${String.format(Locale.US, "%.1f", km)} km, avg ${(avgV * 3.6).roundToInt()} km/h. Was this a ride?",
            tabId = R.id.nav_agent
        )
        LocationTracker.notify(ctx)
    }

    @Synchronized
    fun pendingSession(ctx: Context): SessionInfo? {
        ensure(ctx)
        val s = sessions.lastOrNull { it.confirmed == null } ?: return null
        return SessionInfo(s.id, s.e - s.s, s.dist, s.vSum / maxOf(1, s.vN), suggestMode(s))
    }

    @Synchronized
    fun confirmSession(ctx: Context, id: Long, isRide: Boolean, mode: String?): Boolean {
        ensure(ctx)
        val idx = sessions.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val s = sessions[idx]
        if (!isRide) {
            relabel(ctx, s.s, s.e, 0)
            sessions.removeAt(idx)
        } else {
            s.confirmed = true
            s.mode = mode
            relabel(ctx, s.s, s.e, 1)
        }
        saveSessions(ctx)
        train(ctx)
        LocationTracker.notify(ctx)
        return true
    }

    private fun suggestMode(r: Session): String? {
        val by = HashMap<String, MutableList<Session>>()
        for (s in sessions) {
            val m = s.mode ?: continue
            by.getOrPut(m) { ArrayList() }.add(s)
        }
        var best: String? = null
        var bd = Double.MAX_VALUE
        val rv = r.vSum / maxOf(1, r.vN)
        for ((m, a) in by) {
            if (a.size < 3) continue
            val mv = a.sumOf { it.vSum / maxOf(1, it.vN) } / a.size
            val dist = abs(rv - mv) / maxOf(1.0, mv)
            if (dist < bd) { bd = dist; best = m }
        }
        return best
    }

    @Synchronized
    fun snapshot(ctx: Context): Snapshot {
        ensure(ctx)
        val fromYou = samples.count { it.src == "user" }
        val ev = model?.eval
        return Snapshot(
            enabled = enabled, cells = cells, trained = model?.ok == true,
            samples = samples.size, fromYou = fromYou, auto = samples.size - fromYou,
            sessions = sessions.size, accuracy = ev?.accuracy, evalN = ev?.n ?: 0,
            confidence = (conf * 100).roundToInt().coerceIn(0, 100), status = status, note = note
        )
    }

    @Synchronized
    fun patterns(ctx: Context): Patterns {
        ensure(ctx)
        if (sessions.size < 3) return Patterns(false, 3 - sessions.size, "")
        val med = { a: List<Double> ->
            val b = a.sorted()
            b[b.size / 2]
        }
        val dur = med(sessions.map { (it.e - it.s).toDouble() })
        val dist = med(sessions.map { it.dist })
        val avgV = med(sessions.map { it.vSum / maxOf(1, it.vN) })
        val hours = IntArray(24)
        for (s in sessions) {
            val c = Calendar.getInstance().apply { timeInMillis = s.s }
            hours[c.get(Calendar.HOUR_OF_DAY)]++
        }
        val peak = hours.mapIndexed { h, c -> h to c }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(2).map { it.first }.sorted()
        val weekday = (100.0 * sessions.count {
            val d = Calendar.getInstance().apply { timeInMillis = it.s }.get(Calendar.DAY_OF_WEEK)
            d in Calendar.MONDAY..Calendar.FRIDAY
        } / sessions.size).roundToInt()
        val whenText = if (weekday >= 70) "on weekdays" else if (weekday <= 30) "on weekends" else "across the week"
        val modes = sessions.mapNotNull { it.mode }.groupingBy { it }.eachCount()
        val modeText = if (modes.isNotEmpty()) " Mostly ${modes.maxByOrNull { it.value }?.key}." else ""
        val text = "You ride $whenText, mostly around ${peak.joinToString(" and ") { "$it:00" }}. " +
            "A typical ride is about ${(dur / 60000.0).roundToInt()} min and " +
            "${String.format(Locale.US, "%.1f", dist / 1000.0)} km at ${(avgV * 3.6).roundToInt()} km/h.$modeText"
        return Patterns(true, 0, text)
    }

    @Synchronized
    fun exportCsv(ctx: Context): String {
        ensure(ctx)
        val head = "time,sMean,sStd,sP90,stopRatio,hdgRate,bike,still,walkRun,vehicle,rule,label,source"
        return buildString {
            appendLine(head)
            for (s in samples) {
                append(s.t).append(',')
                append(s.x.joinToString(",") { v -> String.format(Locale.US, "%.4f", v) })
                append(',').append(String.format(Locale.US, "%.4f", s.pr))
                append(',').append(s.y).append(',').append(s.src).append('\n')
            }
        }.trimEnd()
    }

    private fun saveTransient(ctx: Context) {
        val e = sp(ctx).edit()
            .putFloat("rl_conf", conf.toFloat()).putString("rl_status", status)
            .putString("rl_note", note).putInt("rl_on_c", onC).putInt("rl_off_c", offC)
        if (ema != null) e.putFloat("rl_ema", ema!!.toFloat()) else e.remove("rl_ema")
        e.apply()
    }

    private fun saveSamples(ctx: Context) {
        val a = JSONArray()
        for (s in samples) a.put(JSONObject()
            .put("t", s.t).put("x", JSONArray(s.x.toList())).put("pr", s.pr)
            .put("y", s.y).put("src", s.src).put("wt", s.wt))
        sp(ctx).edit().putString("rl_samples", a.toString()).apply()
    }

    private fun saveSessions(ctx: Context) {
        val a = JSONArray()
        for (s in sessions) a.put(sessionToJson(s))
        sp(ctx).edit().putString("rl_sessions", a.toString()).apply()
    }

    private fun saveModel(ctx: Context) {
        val m = model ?: run {
            sp(ctx).edit().remove("rl_model").apply()
            return
        }
        val o = JSONObject()
            .put("ok", m.ok).put("w", JSONArray(m.w.toList())).put("b", m.b)
            .put("mu", JSONArray(m.mu.toList())).put("sd", JSONArray(m.sd.toList()))
            .put("n", m.n).put("at", m.at)
        m.eval?.let {
            o.put("eval", JSONObject()
                .put("n", it.n).put("accuracy", it.accuracy)
                .put("precision", it.precision ?: JSONObject.NULL)
                .put("recall", it.recall ?: JSONObject.NULL))
        }
        sp(ctx).edit().putString("rl_model", o.toString()).apply()
    }

    private fun saveLastWindow(ctx: Context) {
        val w = lastWindow ?: return
        sp(ctx).edit().putString("rl_last_w", JSONObject()
            .put("t", w.t).put("x", JSONArray(w.x.toList())).put("pr", w.pr).toString()).apply()
    }

    private fun saveActive(ctx: Context) {
        val e = sp(ctx).edit()
        val s = active
        if (s == null) e.remove("rl_active") else e.putString("rl_active", sessionToJson(s).toString())
        e.apply()
    }

    private fun clearActive(ctx: Context) {
        active = null
        lastSessionFix = null
        sp(ctx).edit().remove("rl_active").apply()
    }

    private fun sessionToJson(s: Session) = JSONObject()
        .put("id", s.id).put("s", s.s).put("e", s.e).put("dist", s.dist)
        .put("vSum", s.vSum).put("vN", s.vN).put("vMax", s.vMax).put("mov", s.mov)
        .put("cSum", s.cSum).put("wN", s.wN)
        .apply {
            s.aLat?.let { put("aLat", it) }; s.aLng?.let { put("aLng", it) }
            s.bLat?.let { put("bLat", it) }; s.bLng?.let { put("bLng", it) }
            s.mode?.let { put("mode", it) }
            s.confirmed?.let { put("confirmed", it) }
        }

    private fun cell(v: Double) = round(v * 100.0) / 100.0

    private fun clearCells(s: Session) {
        s.aLat = null; s.aLng = null; s.bLat = null; s.bLng = null
    }

    private fun sanitizeCells(s: Session) {
        if (cells) {
            s.aLat = s.aLat?.let(::cell); s.aLng = s.aLng?.let(::cell)
            s.bLat = s.bLat?.let(::cell); s.bLng = s.bLng?.let(::cell)
        } else clearCells(s)
    }

    private fun sessionFromJson(o: JSONObject) = Session(
        id = o.getLong("id"), s = o.getLong("s"), e = o.getLong("e"),
        dist = o.optDouble("dist", 0.0), vSum = o.optDouble("vSum", 0.0),
        vN = o.optInt("vN"), vMax = o.optDouble("vMax", 0.0), mov = o.optInt("mov"),
        cSum = o.optDouble("cSum", 0.0), wN = o.optInt("wN"),
        aLat = if (o.has("aLat")) o.getDouble("aLat") else null,
        aLng = if (o.has("aLng")) o.getDouble("aLng") else null,
        bLat = if (o.has("bLat")) o.getDouble("bLat") else null,
        bLng = if (o.has("bLng")) o.getDouble("bLng") else null,
        mode = if (o.has("mode")) o.getString("mode") else null,
        confirmed = if (o.has("confirmed")) o.getBoolean("confirmed") else null
    )

    private fun modelFromJson(o: JSONObject): Model {
        val w = o.getJSONArray("w")
        val mu = o.getJSONArray("mu")
        val sd = o.getJSONArray("sd")
        val ev = o.optJSONObject("eval")?.let {
            Metrics(it.optInt("n"), it.optDouble("accuracy", 0.0),
                if (it.isNull("precision")) null else it.optDouble("precision"),
                if (it.isNull("recall")) null else it.optDouble("recall"))
        }
        return Model(
            ok = o.optBoolean("ok", false),
            w = DoubleArray(D) { i -> w.optDouble(i, 0.0) },
            b = o.optDouble("b", 0.0),
            mu = DoubleArray(D) { i -> mu.optDouble(i, 0.0) },
            sd = DoubleArray(D) { i -> sd.optDouble(i, 1.0) },
            n = o.optInt("n"), eval = ev, at = o.optLong("at")
        )
    }

    private fun clamp(v: Double, lo: Double, hi: Double) = minOf(hi, maxOf(lo, v))
    private fun sig(z: Double) = 1.0 / (1.0 + exp(-z))
    private fun logit(p: Double): Double {
        val q = clamp(p, 1e-4, 1.0 - 1e-4)
        return ln(q / (1.0 - q))
    }
    private fun dot(w: DoubleArray, x: DoubleArray): Double {
        var s = 0.0
        for (i in w.indices) s += w[i] * x[i]
        return s
    }
    private fun round4(v: Double) = (v * 10000.0).roundToInt() / 10000.0

    private fun bearingBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lng2 - lng1)
        val y = Math.sin(dl) * Math.cos(p2)
        val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    }
}
