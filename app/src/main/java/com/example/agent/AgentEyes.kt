package com.example.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import java.lang.ref.WeakReference

/**
 * What the agent is doing right now. Drives the FAB eye expression from real
 * events (call screening, reply classification, SMS) instead of fake timers.
 * The state is kept locally and resets to IDLE after short-lived events.
 */
object AgentEyes {
    enum class State(val key: String, val res: Int, val timeoutMs: Long = 0L) {
        IDLE("idle", R.drawable.eyes_white_original),
        INCOMING_CALL("incoming", R.drawable.eyes_white_surprised, 6_000L),
        CHECKING("checking", R.drawable.eyes_white_suspicious, 8_000L),
        SPAM("spam", R.drawable.eyes_white_angry, 6_000L),
        LOW_CONFIDENCE("low", R.drawable.eyes_white_skeptical, 5_000L),
        TRUSTED("trusted", R.drawable.eyes_white_happy, 4_000L),
        LISTENING("listening", R.drawable.eyes_white_awake, 4_000L),
        BLOCKED("blocked", R.drawable.eyes_white_blocked, 5_000L),
        ANALYZING("analyzing", R.drawable.eyes_white_analyzing, 6_000L),
        CONFIRM("confirm", R.drawable.eyes_white_squint, 4_000L),
        NEUTRAL("neutral", R.drawable.eyes_white_neutral),
        SLEEPY("sleepy", R.drawable.eyes_white_sleepy);

        companion object {
            fun fromKey(k: String?): State = entries.firstOrNull { it.key == k } ?: IDLE
        }
    }

    private const val KEY = "agentEyeState"
    private val main = Handler(Looper.getMainLooper())
    private class Target(val view: WeakReference<ImageView>, val context: State)
    private val views = ArrayList<Target>()

    @Volatile
    private var state = State.IDLE
    private var loaded = false
    private var resetRunnable: Runnable? = null

    @Synchronized
    fun current(ctx: Context): State {
        ensure(ctx)
        return state
    }

    @Synchronized
    private fun ensure(ctx: Context) {
        if (loaded) return
        val saved = State.fromKey(runCatching {
            Store(ctx.applicationContext).rawPrefs().getString(KEY, null)
        }.getOrNull())
        // Transient states never survive a restart.
        state = if (saved.timeoutMs > 0L) State.IDLE else saved
        loaded = true
    }

    @Synchronized
    fun set(ctx: Context, s: State) {
        val app = ctx.applicationContext
        ensure(app)
        state = s
        runCatching { Store(app).rawPrefs().edit().putString(KEY, s.key).apply() }
        main.post { refresh() }
        RelayWidget.update(app)
        scheduleReset(app, s)
    }

    private fun scheduleReset(ctx: Context, s: State) {
        resetRunnable?.let { main.removeCallbacks(it) }
        resetRunnable = null
        if (s.timeoutMs <= 0L) return
        val r = Runnable { if (state == s) set(ctx, State.IDLE) }
        resetRunnable = r
        main.postDelayed(r, s.timeoutMs)
    }

    /** Attaches an eye view with a fallback expression shown when no event is active. */
    @Synchronized
    fun register(ctx: Context, view: ImageView, context: State = State.IDLE) {
        ensure(ctx)
        views.removeAll { it.view.get() == null || it.view.get() === view }
        views.add(Target(WeakReference(view), context))
        view.setImageResource(shownRes(ctx, context))
    }

    /** What this view should show right now: active event beats its context expression. */
    @Synchronized
    fun shownRes(ctx: Context, context: State): Int {
        ensure(ctx)
        return if (state != State.IDLE) state.res else context.res
    }

    private val previewOrder = State.entries.filter { it != State.IDLE && it.timeoutMs > 0L }

    /** Tap gesture: cycle through the expressions so the FAB can show them. */
    fun previewNext(ctx: Context) {
        val idx = previewOrder.indexOf(current(ctx))
        val next = previewOrder.getOrNull(idx + 1) ?: previewOrder.first()
        set(ctx, next)
    }

    @Synchronized
    private fun refresh() {
        views.removeAll { it.view.get() == null }
        for (t in views) t.view.get()?.setImageResource(if (state != State.IDLE) state.res else t.context.res)
    }
}
