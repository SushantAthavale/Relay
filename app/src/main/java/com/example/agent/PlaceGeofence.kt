package com.example.agent

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices

/** Registers one geofence per enabled place so we know which places the user is at. */
object PlaceGeofence {
    @SuppressLint("MissingPermission")
    fun registerAll(ctx: Context) {
        val store = Store(ctx)
        val client = LocationServices.getGeofencingClient(ctx)
        val pi = pendingIntent(ctx)
        client.removeGeofences(pi)
        store.activePlaceIds = emptySet()
        LocationTracker.start(ctx)
        if (store.locationManual) return
        val places = store.places().filter { it.enabled }
        if (places.isEmpty()) return

        val request = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
        for (pl in places) {
            request.addGeofence(Geofence.Builder()
                .setRequestId(pl.id)
                .setCircularRegion(pl.lat, pl.lng, pl.radius)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                .build())
        }
        client.addGeofences(request.build(), pi)
        // Apply the new zones to the current fix immediately (no "Away" flicker after an edit).
        LocationTracker.reevaluate(ctx)
    }

    /** Stops geofence-driven detection (used in manual mode). */
    fun unregisterAll(ctx: Context) {
        LocationServices.getGeofencingClient(ctx).removeGeofences(pendingIntent(ctx))
    }

    private fun pendingIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val store = Store(c)
        if (store.locationManual) return // manual override wins; ignore geofence events
        val e = GeofencingEvent.fromIntent(i) ?: return
        if (e.hasError()) return
        val ids = e.triggeringGeofences?.map { it.requestId } ?: emptyList()
        when (e.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> store.activePlaceIds = store.activePlaceIds + ids
            Geofence.GEOFENCE_TRANSITION_EXIT -> store.activePlaceIds = store.activePlaceIds - ids.toSet()
        }
        LocationTracker.notify(c)
    }
}