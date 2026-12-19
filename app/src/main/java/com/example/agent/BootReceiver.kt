package com.example.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Geofences don't reliably survive a reboot, so re-register on boot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) {
            PlaceGeofence.registerAll(c)
            Riding.register(c)
        }
    }
}
