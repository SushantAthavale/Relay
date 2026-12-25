package com.example.agent

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Checks GitHub for a newer Relay release/tag and notifies once per version. */
object UpdateChecker {
    private const val NAME = "update_check"
    private const val REPO_API = "https://api.github.com/repos/SushantAthavale/Relay"
    private const val RELEASES_PAGE = "https://github.com/SushantAthavale/Relay/releases"

    fun schedule(c: Context) {
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun check(c: Context) {
        val current = runCatching {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val (latest, url) = latest()
        Log.i("RelayUpdate", "current=$current latest=$latest")
        if (latest == null || !isNewer(latest, current)) return
        val store = Store(c)
        if (store.updateNotifiedVersion == latest) return
        Notifier.postUpdate(c, latest, url)
        store.updateNotifiedVersion = latest
    }

    private fun latest(): Pair<String?, String> {
        var best: String? = null
        var bestUrl = RELEASES_PAGE
        val releases = get("$REPO_API/releases?per_page=10")?.let { runCatching { JSONArray(it) }.getOrNull() }
        if (releases != null) for (i in 0 until releases.length()) {
            val r = releases.optJSONObject(i) ?: continue
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val v = normalize(r.optString("tag_name")) ?: continue
            if (best == null || isNewer(v, best)) {
                best = v
                bestUrl = r.optString("html_url").ifBlank { RELEASES_PAGE }
            }
        }
        val tags = get("$REPO_API/tags?per_page=100")?.let { runCatching { JSONArray(it) }.getOrNull() }
        if (tags != null) for (i in 0 until tags.length()) {
            val v = normalize(tags.optJSONObject(i)?.optString("name").orEmpty()) ?: continue
            if (best == null || isNewer(v, best)) {
                best = v
                bestUrl = RELEASES_PAGE
            }
        }
        return best to bestUrl
    }

    private fun get(url: String): String? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", "Relay-Android")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun normalize(tag: String): String? {
        val m = Regex("^[vV]?(\\d+(?:\\.\\d+)*)$").find(tag.trim()) ?: return null
        return m.groupValues[1]
    }

    private fun parts(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }

    fun isNewer(latest: String, current: String): Boolean {
        val a = parts(latest) ?: return false
        val b = parts(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        runCatching { UpdateChecker.check(applicationContext) }
        return Result.success()
    }
}
