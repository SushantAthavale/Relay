package com.example.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.work.*
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Samples the device location periodically and, in Auto mode, infers Home / Office /
 * College from time-of-day clusters (see Store.inferPlaces). Auto places keep refining
 * until the user edits them; manually edited places are never overwritten.
 */
class PlaceSampler(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        val store = Store(ctx)
        if (store.locationManual) return Result.success()
        if (!hasLocationPermission(ctx)) return Result.success()

        val loc = (try {
            Tasks.await(
                LocationServices.getFusedLocationProviderClient(ctx)
                    .getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null),
                30, TimeUnit.SECONDS)
        } catch (e: Exception) { null }) ?: platformFix(ctx)
        if (loc == null) return Result.retry()

        store.addLocationSample(loc.latitude, loc.longitude, System.currentTimeMillis())

        val detected = store.inferPlaces()
        val current = store.places().toMutableList()
        var changed = false
        for (cand in detected) {
            val idx = current.indexOfFirst { it.id == cand.id }
            if (idx < 0) {
                current.add(cand)
                changed = true
            } else if (current[idx].auto) {
                val old = current[idx]
                if (old.lat != cand.lat || old.lng != cand.lng) {
                    current[idx] = old.copy(lat = cand.lat, lng = cand.lng)
                    changed = true
                }
            }
        }
        val kept = ArrayList<Place>()
        for (pl in current.sortedBy {
            if (!it.auto) -1 else when (it.type) { "home" -> 0; "office" -> 1; "college" -> 2; else -> 3 }
        }) {
            if (pl.auto && kept.any { Place.distanceMeters(pl.lat, pl.lng, it.lat, it.lng) < Store.MIN_PLACE_SEPARATION_M }) {
                changed = true
                continue
            }
            kept.add(pl)
        }
        if (kept.size != current.size) {
            current.clear()
            current.addAll(kept)
        }
        if (changed) {
            store.savePlaces(current)
            PlaceGeofence.registerAll(ctx)
        }
        return Result.success()
    }

    /** Fallback when Play Services location is unavailable (e.g. some emulators). */
    @SuppressLint("MissingPermission")
    private fun platformFix(ctx: Context): Location? {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val last: Location? = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
        if (last != null) return last
        val provider = when {
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) -> LocationManager.GPS_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> LocationManager.NETWORK_PROVIDER
            else -> return null
        }
        var out: Location? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        runCatching {
            lm.requestSingleUpdate(provider, object : android.location.LocationListener {
                override fun onLocationChanged(location: Location) { out = location; latch.countDown() }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }, Looper.getMainLooper())
        }
        runCatching { latch.await(15, TimeUnit.SECONDS) }
        return out
    }

    private fun hasLocationPermission(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val NAME = "place_sampler"

        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<PlaceSampler>(30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(c: Context) {
            WorkManager.getInstance(c).cancelUniqueWork(NAME)
        }
    }
}