package com.example.agent

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** 2x2 showcase widget: the Relay FAB with every eye expression; tap to cycle. */
class RelayFabWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) appWidgetManager.updateAppWidget(id, build(context))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_NEXT) {
            val raw = Store(context).rawPrefs()
            val cur = AgentEyes.State.fromKey(raw.getString(KEY_EXPR, null))
            val states = AgentEyes.State.entries
            val next = states[(states.indexOf(cur) + 1) % states.size]
            raw.edit().putString(KEY_EXPR, next.key).apply()
            refresh(context)
        } else {
            super.onReceive(context, intent)
        }
    }

    companion object {
        private const val ACTION_NEXT = "com.example.agent.action.WIDGET_NEXT_EXPRESSION"
        private const val KEY_EXPR = "fabWidgetExpr"

        private fun refresh(ctx: Context) {
            runCatching {
                val app = ctx.applicationContext
                val mgr = AppWidgetManager.getInstance(app) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(app, RelayFabWidget::class.java))
                if (ids.isEmpty()) return
                val views = build(app)
                for (id in ids) mgr.updateAppWidget(id, views)
            }
        }

        private fun label(s: AgentEyes.State): String = when (s) {
            AgentEyes.State.IDLE -> "Idle"
            AgentEyes.State.INCOMING_CALL -> "Incoming call"
            AgentEyes.State.CHECKING -> "Checking"
            AgentEyes.State.SPAM -> "Spam"
            AgentEyes.State.LOW_CONFIDENCE -> "Low confidence"
            AgentEyes.State.TRUSTED -> "Trusted"
            AgentEyes.State.LISTENING -> "Listening"
            AgentEyes.State.BLOCKED -> "Blocked"
            AgentEyes.State.ANALYZING -> "Analyzing"
            AgentEyes.State.CONFIRM -> "Confirm"
            AgentEyes.State.NEUTRAL -> "Neutral"
            AgentEyes.State.SLEEPY -> "Sleepy"
        }

        private fun build(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_fab)
            val states = AgentEyes.State.entries
            val saved = Store(ctx).rawPrefs().getString(KEY_EXPR, null)
            val state = AgentEyes.State.fromKey(saved)
            val idx = states.indexOf(state).coerceAtLeast(0)
            v.setImageViewResource(R.id.fab_widget_eyes, state.res)
            v.setTextViewText(R.id.fab_widget_label, label(state))
            v.setTextViewText(R.id.fab_widget_count, String.format(java.util.Locale.US, "%02d / %02d", idx + 1, states.size))
            val next = PendingIntent.getBroadcast(
                ctx, 1,
                Intent(ctx, RelayFabWidget::class.java).setAction(ACTION_NEXT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            v.setOnClickPendingIntent(R.id.fab_widget_root, next)
            return v
        }
    }
}
