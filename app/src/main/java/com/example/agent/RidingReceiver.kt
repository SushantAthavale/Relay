package com.example.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity

/** Turns activity-recognition updates into the "riding" flag using an on-device classifier. */
class RidingReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val result = ActivityRecognitionResult.extractResult(i) ?: return
        val acts = result.probableActivities

        val bikeConf = acts.filter { it.type == DetectedActivity.ON_BICYCLE }
            .maxByOrNull { it.confidence }?.confidence ?: 0
        val stillConf = acts.filter { it.type == DetectedActivity.STILL }
            .maxByOrNull { it.confidence }?.confidence ?: 0
        val walkConf = acts.filter { it.type == DetectedActivity.WALKING }
            .maxByOrNull { it.confidence }?.confidence ?: 0
        val runConf = acts.filter { it.type == DetectedActivity.RUNNING }
            .maxByOrNull { it.confidence }?.confidence ?: 0
        val vehConf = acts.filter { it.type == DetectedActivity.IN_VEHICLE }
            .maxByOrNull { it.confidence }?.confidence ?: 0

        val store = Store(c)
        store.lastBikeConf = bikeConf
        store.lastActivities = intArrayOf(bikeConf, stillConf, walkConf, runConf, vehConf)

        // On-device classifier (trained from user corrections) or ON_BICYCLE threshold fallback.
        val was = store.riding
        val prob = store.predictRiding(bikeConf, stillConf, walkConf, runConf, vehConf)
        val next = store.ridingEnabled && Riding.hasPermission(c) && prob >= 0.5
        store.riding = next
        if (was != next) LocationTracker.notify(c)
    }
}
