package com.example.agent

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.util.Calendar

/** 2x2 home-screen widget: premium dark card with the agent's face, live status and today's counts. */
class RelayWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) appWidgetManager.updateAppWidget(id, build(context))
    }

    companion object {
        fun update(ctx: Context) {
            runCatching {
                val app = ctx.applicationContext
                val mgr = AppWidgetManager.getInstance(app) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(app, RelayWidget::class.java))
                if (ids.isEmpty()) return
                val views = build(app)
                for (id in ids) mgr.updateAppWidget(id, views)
            }
        }

        private fun build(ctx: Context): RemoteViews {
            val store = Store(ctx)
            val v = RemoteViews(ctx.packageName, R.layout.widget_relay)

            val roleOk = runCatching {
                val rm = ctx.getSystemService(Context.ROLE_SERVICE) as? android.app.role.RoleManager
                rm?.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING) == true
            }.getOrDefault(false)
            val locOk = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val atPlace = store.atPlace
            val riding = store.riding
            val placesExist = store.places().any { it.enabled }
            val here = if (store.locationManual) "" else store.places().firstOrNull { it.id in store.activePlaceIds }?.label.orEmpty()

            val eye = AgentEyes.current(ctx)
            val live = eye != AgentEyes.State.IDLE

            val title: String
            val sub: String
            val dot: Int
            val expr: AgentEyes.State
            if (live) {
                expr = eye
                when (eye) {
                    AgentEyes.State.INCOMING_CALL -> { title = "Incoming call"; sub = "Checking the caller"; dot = Color.parseColor("#7AB0FF") }
                    AgentEyes.State.CHECKING -> { title = "Screening call"; sub = "Checking the caller"; dot = Color.parseColor("#7AB0FF") }
                    AgentEyes.State.SPAM -> { title = "Spam blocked"; sub = "No reply sent"; dot = Color.parseColor("#FF7A7D") }
                    AgentEyes.State.LOW_CONFIDENCE -> { title = "Unsure caller"; sub = "Review it in Relay"; dot = Color.parseColor("#FBBF24") }
                    AgentEyes.State.TRUSTED -> { title = "Trusted caller"; sub = "Ringing through"; dot = Color.parseColor("#34D399") }
                    AgentEyes.State.LISTENING -> { title = "Riding"; sub = "Screening calls on the move"; dot = Color.parseColor("#34D399") }
                    AgentEyes.State.BLOCKED -> { title = "Blocked caller"; sub = "Silently declined"; dot = Color.parseColor("#FF7A7D") }
                    AgentEyes.State.ANALYZING -> { title = "Analyzing"; sub = "Working on device"; dot = Color.parseColor("#7AB0FF") }
                    AgentEyes.State.CONFIRM -> { title = "All set"; sub = "Saved on device"; dot = Color.parseColor("#34D399") }
                    else -> { title = "Relay active"; sub = "Watching over calls"; dot = Color.parseColor("#34D399") }
                }
            } else {
                when {
                    !store.agentCalls -> {
                        expr = AgentEyes.State.SLEEPY; title = "Paused"; sub = "Call handling is off"; dot = Color.parseColor("#8B8B99")
                    }
                    !roleOk || (!locOk && !riding) -> {
                        expr = AgentEyes.State.INCOMING_CALL; title = "Action needed"; sub = "Open Relay to finish setup"; dot = Color.parseColor("#FF7A7D")
                    }
                    riding -> {
                        expr = AgentEyes.State.LISTENING; title = "Riding"; sub = "Screening calls on the move"; dot = Color.parseColor("#34D399")
                    }
                    atPlace -> {
                        expr = AgentEyes.State.TRUSTED
                        title = if (here.isNotBlank()) "At $here" else if (store.locationManual) "At a place" else "At your place"
                        sub = "Screening calls now"; dot = Color.parseColor("#34D399")
                    }
                    placesExist || store.locationManual -> {
                        expr = AgentEyes.State.NEUTRAL; title = "Away"; sub = "Watching saved places"; dot = Color.parseColor("#7AB0FF")
                    }
                    else -> {
                        expr = AgentEyes.State.ANALYZING; title = "Detecting"; sub = "Learning your places"; dot = Color.parseColor("#FBBF24")
                    }
                }
            }

            var screened = 0
            var spam = 0
            runCatching {
                val a = JSONArray(store.eventsTodayJson())
                for (i in 0 until a.length()) {
                    val t = a.optJSONObject(i)?.optString("type")
                    if (t == "screened") screened++
                    if (t == "spam") spam++
                }
            }

            v.setImageViewResource(R.id.widget_eyes, expr.res)
            v.setTextViewText(R.id.widget_title, title)
            v.setTextViewText(R.id.widget_sub, sub)
            v.setTextColor(R.id.widget_dot, dot)
            v.setTextViewText(R.id.widget_screened, screened.toString())
            v.setTextViewText(R.id.widget_spam, spam.toString())

            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            v.setOnClickPendingIntent(R.id.widget_root, open)
            return v
        }
    }
}
