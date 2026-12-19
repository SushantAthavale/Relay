package com.example.agent

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition

/** Registers periodic activity updates so we can detect bike rides. */
object Riding {
    private const val INTERVAL_MS = 60_000L
    private const val REQ = 1001

    fun hasPermission(c: Context) = ContextCompat.checkSelfPermission(
        c, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun equipped(c: Context) = Store(c).ridingEnabled && hasPermission(c)

    private fun pending(c: Context): PendingIntent {
        val i = Intent(c, RidingReceiver::class.java)
        return PendingIntent.getBroadcast(c, REQ, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun register(c: Context) {
        if (!equipped(c)) return
        runCatching { ActivityRecognition.getClient(c).requestActivityUpdates(INTERVAL_MS, pending(c)) }
    }

    fun unregister(c: Context) {
        runCatching { ActivityRecognition.getClient(c).removeActivityUpdates(pending(c)) }
        Store(c).riding = false
    }
}
