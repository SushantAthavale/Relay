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
        val values = intArrayOf(bikeConf, stillConf, walkConf, runConf, vehConf)
        store.lastActivities = values

        // Rule + learned on-device model: speed/heading features from GPS and activity probabilities.
        RideLearner.onActivity(c, values)
    }
}
