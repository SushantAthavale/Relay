package com.example.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Live location tracking using the platform LocationManager (GPS + network).
 * Updates on-device place state by distance with an exit margin, so leaving a place
 * turns screening off automatically even without Play Services geofences.
 */
object LocationTracker {
    const val ACTION_STATE = "com.example.agent.STATE"
    private const val MAX_ACCURACY_M = 150.0
    private const val EXIT_MARGIN_M = 30.0
    private const val REQ_GPS = 2001
    private const val REQ_NET = 2002

    fun hasPermission(c: Context): Boolean =
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Nudges open screens to refresh their place/location state. */
    fun notify(ctx: Context) {
        runCatching { ctx.sendBroadcast(Intent(ACTION_STATE).setPackage(ctx.packageName)) }
        RelayWidget.update(ctx)
    }

    // LocationManager rejects immutable PendingIntents. Safe here: the intent is explicit
    // to our own non-exported LocationReceiver and the PendingIntent is only given to the system.
    private fun pi(ctx: Context, provider: String, req: Int): PendingIntent {
        val i = Intent(ctx, LocationReceiver::class.java).setAction("${ctx.packageName}.LOCATION_$provider")
        return PendingIntent.getBroadcast(ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
    }

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        if (!hasPermission(ctx)) return
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 30) {
            if (providerOn(lm, LocationManager.GPS_PROVIDER))
                runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 15_000L, 10f, pi(ctx, LocationManager.GPS_PROVIDER, REQ_GPS)) }
                    .onFailure { android.util.Log.w("RelayLoc", "gps register failed", it) }
            if (providerOn(lm, LocationManager.NETWORK_PROVIDER))
                runCatching { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30_000L, 25f, pi(ctx, LocationManager.NETWORK_PROVIDER, REQ_NET)) }
                    .onFailure { android.util.Log.w("RelayLoc", "network register failed", it) }
        } else {
            appCtx = ctx.applicationContext
            runCatching {
                if (providerOn(lm, LocationManager.GPS_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 15_000L, 10f, legacyListener, Looper.getMainLooper())
                if (providerOn(lm, LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30_000L, 25f, legacyListener, Looper.getMainLooper())
            }
        }
        bestLastKnown(lm)?.let { handle(ctx, it, false) }
    }

    /** Requests one fresh fix (used by the Refresh button). */
    @SuppressLint("MissingPermission")
    fun requestFresh(ctx: Context) {
        if (!hasPermission(ctx)) return
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        bestLastKnown(lm)?.let { handle(ctx, it, true) }
        val provider = when {
            providerOn(lm, LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            providerOn(lm, LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return
        }
        runCatching {
            lm.requestSingleUpdate(provider, object : android.location.LocationListener {
                override fun onLocationChanged(location: Location) { handle(ctx, location, true) }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }, Looper.getMainLooper())
        }
    }

    private fun providerOn(lm: LocationManager, p: String) = runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)

    /**
     * Recomputes which places the user is inside right away from the newest known fix.
     * Called after a zone is resized/moved so state updates without waiting for a GPS fix.
     */
    fun reevaluate(ctx: Context) {
        val store = Store(ctx)
        if (store.locationManual) return
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        var best: Location? = bestLastKnown(lm)
        val sl = store.lastLocLat.toDouble()
        val sn = store.lastLocLng.toDouble()
        if (!sl.isNaN() && !sn.isNaN()) {
            val stored = Location("relay").apply {
                latitude = sl; longitude = sn
                time = store.lastLocAt
                accuracy = store.lastLocAcc.coerceAtLeast(1f)
            }
            if (best == null || stored.time > best.time) best = stored
        }
        best?.let { handle(ctx, it, true) }
    }

    private fun bestLastKnown(lm: LocationManager): Location? =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { it.hasAccuracy() && it.accuracy <= MAX_ACCURACY_M }
            .maxByOrNull { it.time }

    fun handle(ctx: Context, loc: Location, notifyAlways: Boolean) {
        val store = Store(ctx)
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 50.0
        if (acc <= 500.0) {
            store.lastLocLat = loc.latitude.toFloat()
            store.lastLocLng = loc.longitude.toFloat()
            store.lastLocAcc = acc.toFloat()
            store.lastLocAt = System.currentTimeMillis()
        }
        RideLearner.onLocationFix(ctx, loc, acc)
        var changed = false
        if (!store.locationManual && acc <= MAX_ACCURACY_M) {
            val prev = store.activePlaceIds
            val exitMargin = maxOf(EXIT_MARGIN_M, acc)
            val active = HashSet<String>()
            for (pl in store.places()) {
                if (!pl.enabled) continue
                val d = Place.distanceMeters(loc.latitude, loc.longitude, pl.lat, pl.lng)
                if (d <= pl.radius + if (pl.id in prev) exitMargin else 0.0) active.add(pl.id)
            }
            if (active != prev) {
                store.activePlaceIds = active
                changed = true
            }
        }
        if (changed || notifyAlways) notify(ctx)
    }

    private var appCtx: Context? = null
    private val legacyListener = object : android.location.LocationListener {
        override fun onLocationChanged(location: Location) { appCtx?.let { handle(it, location, false) } }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
}

class LocationReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val loc: Location? = if (Build.VERSION.SDK_INT >= 33) {
            runCatching { i.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location::class.java) }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            runCatching { i.getParcelableExtra<Location>(LocationManager.KEY_LOCATION_CHANGED) }.getOrNull()
        }
        val fixed = loc ?: runCatching { com.google.android.gms.location.LocationResult.extractResult(i)?.lastLocation }.getOrNull()
        if (fixed != null) LocationTracker.handle(c, fixed, false)
    }
}
