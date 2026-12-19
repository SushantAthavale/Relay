package com.example.agent

import android.annotation.SuppressLint
import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator

/** Distinctive "short-short-long" buzz so an important reply is recognizable by feel. */
object Vibrate {
    // delay, buzz, rest, buzz, rest, buzz  ->  di-di-daaa
    private val IMPORTANT = longArrayOf(0, 250, 120, 250, 120, 600)

    @SuppressLint("MissingPermission")
    fun important(c: Context) {
        val v = c.getSystemService(Vibrator::class.java) ?: return
        if (!v.hasVibrator()) return
        v.vibrate(VibrationEffect.createWaveform(IMPORTANT, -1))
    }
}
