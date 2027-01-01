package com.example.agent

import android.animation.ValueAnimator
import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.work.WorkManager
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import com.google.android.material.R as M3

class MainActivity : AppCompatActivity() {
    private lateinit var screen: FrameLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var nav: LinearLayout
    private val navItems = LinkedHashMap<Int, LinearLayout>()
    private var currentTab = R.id.nav_home
    private var lastRenderedTab = -1
    private val scrollPositions = HashMap<Int, Int>()
    private val expandedMessages = mutableSetOf<String>()
    private val bowlbyTypeface by lazy { ResourcesCompat.getFont(this, R.font.bowlby_one_sc) ?: Typeface.DEFAULT }
    private val montserratBold by lazy {
        ResourcesCompat.getFont(this, R.font.montserrat_bold) ?: Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private var pendingRideMode: String? = null

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        bgLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        Riding.register(this)
        render()
    }
    private val bgLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        PlaceGeofence.registerAll(this)
        requestScreeningRole()
        render()
    }
    private val role = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    private val phonePerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) showSimDialog()
        else Toast.makeText(this, "Phone permission needed to pick a SIM", Toast.LENGTH_LONG).show()
    }
    private val ridingPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Riding.register(this)
        else { Store(this).ridingEnabled = false; Toast.makeText(this, "Activity permission needed to detect rides", Toast.LENGTH_LONG).show() }
        render()
    }

    private val pickContact = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val uri = res.data?.data ?: return@registerForActivityResult
        runCatching { contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) Store(this).addDirect(it.getString(0), it.getString(1) ?: "") } }
        render()
    }
    private var pendingPlaceId: String? = null
    private val backupCreate = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        askBackupPassword("Set backup password", "Save backup", confirm = true) { pw -> writeBackup(uri, pw) }
    }
    private fun writeBackup(uri: android.net.Uri, password: String) {
        val ok = runCatching {
            val json = Store(this).exportBackupJson()
            val body = BackupCrypto.encrypt(json, password)
            contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                ?: error("Cannot write file")
        }.isSuccess
        AgentEyes.set(this, if (ok) AgentEyes.State.CONFIRM else AgentEyes.State.LOW_CONFIDENCE)
        Toast.makeText(this, if (ok) "Password-protected backup saved" else "Backup failed", Toast.LENGTH_SHORT).show()
    }
    private val backupOpen = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Cannot read file")
        }.getOrNull()
        if (text == null) {
            Toast.makeText(this, "Restore failed: cannot read file", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        if (BackupCrypto.isEncrypted(text)) {
            promptRestorePassword(text, firstTry = true)
        } else {
            restoreBackup(text, null)
        }
    }
    private fun promptRestorePassword(text: String, firstTry: Boolean) {
        askBackupPassword(
            if (firstTry) "Enter backup password" else "Wrong password. Try again",
            "Verify & restore",
            confirm = false
        ) { pw ->
            val plain = runCatching { BackupCrypto.decrypt(text, pw) }.getOrNull()
            if (plain == null) {
                Toast.makeText(this, "Wrong password", Toast.LENGTH_SHORT).show()
                promptRestorePassword(text, firstTry = false)
            } else {
                restoreBackup(plain, pw)
            }
        }
    }
    private fun restoreBackup(text: String, password: String?) {
        val res = runCatching {
            val plain = if (password != null && BackupCrypto.isEncrypted(text)) BackupCrypto.decrypt(text, password) else text
            Store(this).restoreBackupJson(plain)
        }
        if (res.isSuccess) {
            AgentEyes.set(this, AgentEyes.State.CONFIRM)
            setThemeMode(Store(this).themeMode)
            Toast.makeText(this, "Backup verified & restored", Toast.LENGTH_SHORT).show()
        } else {
            AgentEyes.set(this, AgentEyes.State.LOW_CONFIDENCE)
            Toast.makeText(this, "Restore failed: ${res.exceptionOrNull()?.message ?: "invalid backup"}", Toast.LENGTH_SHORT).show()
        }
    }
    private fun askBackupPassword(title: String, positive: String, confirm: Boolean, onOk: (String) -> Unit) {
        fun field(hint: String) = android.widget.EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            this.hint = hint
        }
        val input = field("Password (at least 4 characters)")
        val confirmInput = if (confirm) field("Confirm password") else null
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
            if (confirmInput != null) addView(confirmInput)
        }
        val dialog = MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(positive, null).create()
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val pw = input.text.toString()
            when {
                pw.length < 4 -> Toast.makeText(this, "Password must be at least 4 characters", Toast.LENGTH_SHORT).show()
                confirmInput != null && confirmInput.text.toString() != pw ->
                    Toast.makeText(this, "Passwords do not match", Toast.LENGTH_SHORT).show()
                else -> {
                    dialog.dismiss()
                    onOk(pw)
                }
            }
        }
    }
    private val mapPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val pid = res.data?.getStringExtra("placeId") ?: pendingPlaceId
        pendingPlaceId = null
        if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val d = res.data ?: return@registerForActivityResult
        val lat = d.getDoubleExtra("lat", Double.NaN)
        val lng = d.getDoubleExtra("lng", Double.NaN)
        if (lat.isNaN() || lng.isNaN()) return@registerForActivityResult
        val radius = d.getDoubleExtra("radius", Double.NaN).let { if (it.isNaN()) null else it.toFloat() }
        val store = Store(this)
        val target = if (pid != null) store.places().firstOrNull { it.id == pid } else null
        if (target != null) {
            store.upsertPlace(target.copy(lat = lat, lng = lng, radius = radius ?: target.radius, auto = false))
            PlaceGeofence.registerAll(this)
            render()
        } else {
            showPlaceEditor(null, lat, lng, radius)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(when (Store(this).themeMode) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        })
        super.onCreate(savedInstanceState)
        // Block screenshots/screen recording/recent-apps thumbnails of call logs and messages.
        if (Store(this).secureScreen) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        currentTab = savedInstanceState?.getInt("tab", currentTab) ?: intent.getIntExtra("tab", currentTab)
        screen = FrameLayout(this)
        toolbar = MaterialToolbar(this).apply {
            setBackgroundColor(c(android.R.attr.colorBackground))
            setTitleTextAppearance(this@MainActivity, M3.style.TextAppearance_Material3_TitleLarge)
            setTitleTextColor(c(M3.attr.colorOnSurface))
            setContentInsetsRelative(dp(20), dp(20))
            elevation = 0f
        }
        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(32).toFloat()
                setColor(c(M3.attr.colorSurface))
                setStroke(dp(1), c(M3.attr.colorOutlineVariant))
            }
            elevation = dp(6).toFloat()
        }
        for ((id, label, icon) in listOf(
            Triple(R.id.nav_home, "Home", R.drawable.ic_home),
            Triple(R.id.nav_calls, "Calls", R.drawable.ic_calls),
            Triple(R.id.nav_messages, "Messages", R.drawable.ic_messages),
            Triple(R.id.nav_agent, "Agent", R.drawable.ic_agent),
            Triple(R.id.nav_settings, "Settings", R.drawable.ic_settings)
        )) {
            val iv = ImageView(this).apply {
                setImageResource(icon)
                contentDescription = label
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(13), dp(13), dp(13), dp(13))
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                tag = iv
                setOnClickListener { currentTab = id; render() }
                addView(iv)
            }
            navItems[id] = item
            nav.addView(item, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(c(android.R.attr.colorBackground))
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(screen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply { weight = 1f })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(c(android.R.attr.colorBackground))
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(nav, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                bottomMargin = dp(16)
                marginStart = dp(16)
                marginEnd = dp(16)
            })
        })
        perms.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACTIVITY_RECOGNITION))
        SummaryWorker.schedule(this)
        PlaceSampler.schedule(this)
        UpdateChecker.schedule(this)
        checkAndShowIntro()
    }

    private fun checkAndShowIntro() {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val prefs = getSharedPreferences("relay_intro", MODE_PRIVATE)
        if (prefs.getString("last_intro_date", "") == today) { promptForNameIfNeeded(); return }

        val bg = c(android.R.attr.colorBackground)
        // Pick the logo animation by the actual background it sits on, not the system mode,
        // so a black logo can never land on a dark background (or white on white).
        val rawId = if (ColorUtils.calculateLuminance(bg) < 0.5) R.raw.intro_white else R.raw.intro_black

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(bg)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            elevation = 100f
            isClickable = true
            isFocusable = true
        }

        val img = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.CENTER
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            try {
                val source = ImageDecoder.createSource(resources, rawId)
                val drawable = ImageDecoder.decodeDrawable(source)
                setImageDrawable(drawable)
                if (drawable is AnimatedImageDrawable) {
                    drawable.start()
                    drawable.registerAnimationCallback(object : Animatable2.AnimationCallback() {
                        override fun onAnimationEnd(d: Drawable?) {
                            dismissIntro(overlay, today, prefs)
                        }
                    })
                } else {
                    postDelayed({ dismissIntro(overlay, today, prefs) }, 3000)
                }
            } catch (e: Exception) {
                dismissIntro(overlay, today, prefs)
                return
            }
        }

        overlay.addView(img)
        overlay.setOnClickListener { dismissIntro(overlay, today, prefs) }

        val root = findViewById<ViewGroup>(android.R.id.content)
        root.addView(overlay)
    }

    private fun dismissIntro(overlay: FrameLayout, today: String, prefs: android.content.SharedPreferences) {
        prefs.edit().putString("last_intro_date", today).apply()
        val root = findViewById<ViewGroup>(android.R.id.content)
        root.removeView(overlay)
        promptForNameIfNeeded()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { if (!isFinishing && !isDestroyed) render() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val tab = intent.getIntExtra("tab", 0)
        if (tab != 0) { currentTab = tab; render() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tab", currentTab)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        ContactNames.clearCache()
        syncStarredContacts()
        Riding.register(this)
        LocationTracker.start(this)
        ContextCompat.registerReceiver(this, stateReceiver, IntentFilter(LocationTracker.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
        render()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        window.decorView.postDelayed({ if (!isFinishing && !isDestroyed && hasWindowFocus()) checkAndShowIntro() }, 400)
    }

    override fun onPause() {
        runCatching { unregisterReceiver(stateReceiver) }
        super.onPause()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun c(attr: Int) = MaterialColors.getColor(screen, attr)

    // ---- rendering ----------------------------------------------------------

    private fun render() {
        RelayWidget.update(this)
        val name = Store(this).userName.trim()
        toolbar.title = when (currentTab) {
            R.id.nav_calls -> "Calls"
            R.id.nav_messages -> "Messages"
            R.id.nav_agent -> "Agent"
            R.id.nav_settings -> "Settings"
            else -> if (name.isBlank()) "Relay" else "Hi, $name"
        }
        val homeGreeting = currentTab == R.id.nav_home && name.isNotBlank()
        for (i in 0 until toolbar.childCount) {
            val tv = toolbar.getChildAt(i) as? TextView ?: continue
            if (homeGreeting) tv.setTypeface(montserratBold, Typeface.BOLD)
            else tv.setTypeface(null, Typeface.BOLD)
        }
        val tabChanged = currentTab != lastRenderedTab
        lastRenderedTab = currentTab
        for ((id, item) in navItems) {
            val iv = item.tag as ImageView
            val sel = id == currentTab
            item.background = if (sel) GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(c(M3.attr.colorPrimary)) } else null
            iv.setColorFilter(c(if (sel) M3.attr.colorOnPrimary else M3.attr.colorOnSurfaceVariant))
            if (sel && tabChanged) {
                item.scaleX = 0.9f
                item.scaleY = 0.9f
                item.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
            }
        }
        screen.removeAllViews()
        screen.addView(page { col ->
            when (currentTab) {
                R.id.nav_calls -> renderCalls(col)
                R.id.nav_messages -> renderMessages(col)
                R.id.nav_agent -> renderAgent(col)
                R.id.nav_settings -> renderSettings(col)
                else -> renderHome(col)
            }
        })
        (screen.getChildAt(0) as? ScrollView)?.scrollTo(0, scrollPositions[currentTab] ?: 0)
        if (tabChanged && ValueAnimator.areAnimatorsEnabled()) {
            screen.getChildAt(0)?.apply {
                alpha = 0f
                translationY = dp(12).toFloat()
                animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }

    private fun page(block: (LinearLayout) -> Unit): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(112))
        }
        block(col)
        return ScrollView(this).apply {
            setBackgroundColor(c(android.R.attr.colorBackground))
            isFillViewport = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(24))
            setOnScrollChangeListener(View.OnScrollChangeListener { _, _, y, _, _ -> scrollPositions[currentTab] = y })
            addView(col)
        }
    }

    private fun renderHome(col: LinearLayout) {
        val store = Store(this)
        val evs = events().filter { it.optLong("t") >= todayStart() }
        val screened = evs.count { it.optString("type") == "screened" }
        val sent = evs.count { it.optString("type") == "sent" }
        val important = evs.count { it.optString("type") == "reply" && it.optString("label").equals("important", true) }

        val roleOk = runCatching { getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true }.getOrDefault(false)
        val locOk = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val homeExpr = when {
            !store.agentCalls -> AgentEyes.State.SLEEPY
            !roleOk || (!locOk && !store.riding) -> AgentEyes.State.INCOMING_CALL
            store.riding -> AgentEyes.State.LISTENING
            store.atPlace -> AgentEyes.State.TRUSTED
            store.places().any { it.enabled } || store.locationManual -> AgentEyes.State.NEUTRAL
            else -> AgentEyes.State.ANALYZING
        }
        col.addView(hero {
            addView(row {
                addView(agentFab(72, homeExpr))
                addView(textBlock {
                    addView(text("Relay", Style.titleLarge, Color.colorOnPrimary).apply { typeface = bowlbyTypeface })
                    addView(text("Zero-cost call screening", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.7f })
                }.apply { setPadding(dp(16), 0, 0, 0) })
            }.apply { gravity = Gravity.CENTER_VERTICAL })
            addView(spacer(14))
            val needsSetup = store.agentCalls && (!roleOk || (!locOk && !store.riding))
            addView(row {
                when {
                    !store.agentCalls -> {
                        addView(chip("Paused", M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant))
                        addView(text("Call handling is off in Agent", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                    !roleOk -> {
                        addView(chip("Action needed", M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer))
                        addView(text("Tap to allow call screening", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                    !locOk && !store.riding -> {
                        addView(chip("Action needed", M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer))
                        addView(text("Location permission needed for places", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                    store.riding -> {
                        addView(chip("Riding", M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer))
                        addView(text("Screening calls while you ride", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                    store.atPlace -> {
                        val here = if (store.locationManual) "" else store.places().firstOrNull { it.id in store.activePlaceIds }?.label.orEmpty()
                        addView(chip("Active", M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer))
                        addView(text(if (store.locationManual) "Manually marked as at a place" else "Screening calls at ${here.ifBlank { "your place" }}", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                    store.places().any { it.enabled } || store.locationManual -> {
                        addView(chip("Away", M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant))
                        addView(text("Not at a saved place right now", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                    else -> {
                        addView(chip("Detecting", M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer))
                        addView(text("Learning your places from location", Style.bodyMedium, Color.colorOnPrimary).apply { alpha = 0.8f; setPadding(dp(10), 0, 0, 0) })
                    }
                }
            }.apply {
                gravity = Gravity.CENTER_VERTICAL
                if (!store.agentCalls || needsSetup) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        when {
                            store.agentCalls && !roleOk -> requestScreeningRole()
                            !store.agentCalls -> { currentTab = R.id.nav_agent; render() }
                            !locOk -> perms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
                        }
                    }
                }
            })
            addView(spacer(16))
            addView(row {
                val metrics = listOf(screened.toString() to "Calls screened", sent.toString() to "Auto-replies", important.toString() to "Important")
                metrics.forEachIndexed { i, m ->
                    if (i > 0) addView(View(this@MainActivity).apply {
                        setBackgroundColor(c(M3.attr.colorOnPrimary))
                        alpha = 0.25f
                        layoutParams = LinearLayout.LayoutParams(dp(1), dp(36)).apply { leftMargin = dp(8); rightMargin = dp(8) }
                    })
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(m.first, Style.titleLarge, Color.colorOnPrimary, true))
                        addView(text(m.second, Style.bodySmall, Color.colorOnPrimary).apply { alpha = 0.7f })
                    }, lp(1f))
                }
            })
        })

        if (store.lastSummary.isNotBlank()) {
            val summaryTitle = store.lastSummaryTitle.ifBlank { "Relay Summary" }
            val summaryBody = store.lastSummary
            val summaryCardText = summaryBody.substringAfter("\n\n", summaryBody)
            col.addView(section("Latest summary"))
            col.addView(card {
                addView(row {
                    addView(textBlock {
                        addView(text(summaryTitle, Style.titleMedium, Color.onSurface, true))
                        addView(text("Generated ${stamp(store.lastSummaryAt)}", Style.bodySmall, Color.onSurfaceVariant))
                    }, lp(1f))
                    addView(btn("Share", BtnKind.tonal) { shareSummary(summaryTitle, summaryBody) }.apply {
                        icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_share)
                        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                        iconTint = ColorStateList.valueOf(c(M3.attr.colorOnSurface))
                    })
                }.apply { gravity = Gravity.CENTER_VERTICAL })
                addView(spacer(12))
                addView(text(summaryCardText, Style.bodyMedium, Color.onSurface))
            })
        }

        if (store.places().none { it.enabled } && !store.locationManual && !store.riding) {
            col.addView(section("Get started"))
            col.addView(card {
                addView(text("Add your places", Style.titleMedium, Color.onSurface, true))
                addView(spacer(4))
                addView(text("Home, Office and College are auto-detected over time, or pick a place on the map to start right away — free, no API key.", Style.bodyMedium, Color.onSurfaceVariant))
                addView(spacer(12))
                addView(btn("Pick a place on the map", BtnKind.filled) { pickPlaceOnMap(null, null, null) })
            })
            return
        }

        col.addView(section("Recent activity"))
        val recent = events().filter {
            it.optString("type") in listOf("screened", "reply", "spam", "review")
        }.reversed()
        if (recent.isEmpty()) {
            col.addView(card { addView(text("No activity yet. Screened calls, spam blocks, reviews and replies will appear here.", Style.bodyMedium, Color.onSurfaceVariant)) })
        } else for (e in recent) {
            val type = e.optString("type")
            val number = e.optString("number", "unknown")
            val name = ContactNames.nameFor(this, number)
            val t = stamp(e.optLong("t"))
            col.addView(card {
                addView(row {
                    addView(iconCircle(if (type == "reply") R.drawable.ic_messages else R.drawable.ic_calls))
                    addView(textBlock {
                        addView(text(name ?: number, Style.titleMedium, Color.onSurface, true))
                        when (type) {
                            "screened" -> addView(text("Screened · $t", Style.bodySmall, Color.onSurfaceVariant))
                            "spam" -> addView(text("Spam blocked · $t", Style.bodySmall, Color.onSurfaceVariant))
                            "review" -> addView(text("Not texted · $t", Style.bodySmall, Color.onSurfaceVariant))
                            else -> {
                                val body = e.optString("text").replace('\n', ' ')
                                val preview = if (body.length > 48) body.take(48) + "…" else body
                                addView(text((if (preview.isBlank()) "Reply" else "“$preview”") + " · $t", Style.bodySmall, Color.onSurfaceVariant))
                            }
                        }
                    })
                    when (type) {
                        "screened" -> {
                            val mode = e.optString("label").takeIf { it in Place.REPLY_MODES } ?: Place.MODE_BOTH
                            if (mode != Place.MODE_REPLY) addView(chip("Messaged", M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer))
                            else addView(chip("Silent", M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant))
                        }
                        "spam" -> addView(chip("Spam", M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant))
                        "review" -> addView(chip("Review", M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer))
                        else -> {
                            val (bg, fg, tag) = when (e.optString("label").lowercase()) {
                                "important" -> Triple(M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer, "Important")
                                "delivery" -> Triple(M3.attr.colorSecondaryContainer, M3.attr.colorOnSecondaryContainer, "Delivery")
                                "spam" -> Triple(M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant, "Spam")
                                else -> Triple(M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer, "Routine")
                            }
                            addView(chip(tag, bg, fg))
                        }
                    }
                }.apply { gravity = Gravity.CENTER_VERTICAL })
            }.apply {
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    currentTab = if (type == "screened" || type == "spam" || type == "review") R.id.nav_calls else R.id.nav_messages
                    render()
                }
            })
        }
    }

    private fun renderCalls(col: LinearLayout) {
        val store = Store(this)
        col.addView(section("Always receive"))

        val direct = runCatching { JSONObject(store.directJson()) }.getOrDefault(JSONObject())
        val keys = direct.keys().asSequence().toList()
        if (keys.isEmpty()) {
            col.addView(card { addView(text("No direct contacts yet.", Style.bodyMedium, Color.onSurfaceVariant)) })
        } else for (k in keys) {
            val label = direct.optString(k, k)
            col.addView(card {
                addView(row {
                    addView(avatar(label))
                    addView(textBlock {
                        addView(text(label, Style.titleMedium, Color.onSurface, true))
                        addView(text(k, Style.bodySmall, Color.onSurfaceVariant))
                    })
                    addView(btn("Remove", BtnKind.text) { Store(this@MainActivity).removeDirect(k); render() })
                }.apply { gravity = Gravity.CENTER_VERTICAL })
            })
        }
        col.addView(btn("Add contact", BtnKind.outlined) { addContact() })

        col.addView(section("Screened calls"))
        val calls = events().filter { it.optString("type") == "screened" && it.optLong("t") >= todayStart() }.reversed()
        if (calls.isEmpty()) {
            col.addView(card { addView(text("No screened calls yet.", Style.bodyMedium, Color.onSurfaceVariant)) })
        } else {
            col.addView(text("${calls.size} screened call(s) today.", Style.bodyMedium, Color.onSurfaceVariant))
            for (e in calls) {
                val number = e.optString("number", "unknown")
                val name = ContactNames.nameFor(this, number)
                val mode = e.optString("label").takeIf { it in Place.REPLY_MODES } ?: Place.MODE_BOTH
                val messaged = mode != Place.MODE_REPLY
                col.addView(card {
                    addView(row {
                        addView(iconCircle(R.drawable.ic_calls))
                        addView(textBlock {
                            addView(text(name ?: number, Style.titleMedium, Color.onSurface, true))
                            addView(text(if (name != null) "$number · Screened · ${hhmm(e.optLong("t"))}" else "Screened · ${hhmm(e.optLong("t"))}", Style.bodySmall, Color.onSurfaceVariant))
                        })
                        if (messaged) addView(chip("Messaged", M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer))
                        else addView(chip("Silent", M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant))
                    }.apply { gravity = Gravity.CENTER_VERTICAL })
                })
            }
        }

        val today = events().filter { it.optLong("t") >= todayStart() }
        val spamCount = today.count { it.optString("type") == "spam" }
        val reviews = today.filter {
            it.optString("type") == "review" && !store.isSafe(it.optString("number")) && !store.isBlocked(it.optString("number"))
        }.reversed()
        if (spamCount > 0 || reviews.isNotEmpty()) {
            col.addView(section("Review"))
            if (spamCount > 0) col.addView(text("$spamCount spam call(s) blocked today with no reply.", Style.bodyMedium, Color.onSurfaceVariant))
            for (e in reviews) {
                val number = e.optString("number", "unknown")
                val name = ContactNames.nameFor(this, number)
                col.addView(card {
                    addView(row {
                        addView(iconCircle(R.drawable.ic_calls))
                        addView(textBlock {
                            addView(text(name ?: number, Style.titleMedium, Color.onSurface, true))
                            addView(text("Not texted · ${hhmm(e.optLong("t"))}", Style.bodySmall, Color.onSurfaceVariant))
                        })
                    }.apply { gravity = Gravity.CENTER_VERTICAL })
                    addView(spacer(8))
                    addView(text("Why: ${e.optString("label").ifBlank { "unknown caller" }}", Style.bodySmall, Color.onSurfaceVariant))
                    addView(spacer(12))
                    addView(row {
                        addView(btn("Not spam", BtnKind.tonal) { Store(this@MainActivity).markSafe(number); render() }, lp(1f))
                        addView(gap(8))
                        addView(btn("Block", BtnKind.outlined) { Store(this@MainActivity).markBlocked(number); render() }, lp(1f))
                    })
                })
            }
        }
    }

    private fun addContact() { pickContact.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }

    private fun langLabel(code: String) = when (code) { "mr" -> "मराठी"; "hi" -> "हिंदी"; else -> "English" }

    private fun renderMessages(col: LinearLayout) {
        val store = Store(this)

        col.addView(section("Reply language"))
        col.addView(card {
            addView(row {
                listOf("en" to "English", "mr" to "मराठी", "hi" to "हिंदी").forEachIndexed { i, (code, label) ->
                    if (i > 0) addView(gap(8))
                    addView(btn(label, if (store.replyLanguage == code) BtnKind.filled else BtnKind.tonal) {
                        Store(this@MainActivity).replyLanguage = code
                        render()
                    }, lp(1f))
                }
            })
        })

        col.addView(section("Auto-replies"))
        col.addView(card {
            addView(text("At the office", Style.titleMedium, Color.onSurface, true))
            addView(spacer(4))
            addView(text(store.replyTemplate(false), Style.bodyLarge, Color.onSurface))
            addView(spacer(12))
            addView(btn("Edit office message", BtnKind.tonal) { editMessage("Office auto-reply (${langLabel(store.replyLanguage)})", store.replyTemplate(false)) { Store(this@MainActivity).setReplyTemplate(false, store.replyLanguage, it) } })
        })
        col.addView(card {
            addView(text("While riding a bike", Style.titleMedium, Color.onSurface, true))
            addView(spacer(4))
            addView(text(store.replyTemplate(true), Style.bodyLarge, Color.onSurface))
            addView(spacer(12))
            addView(btn("Edit riding message", BtnKind.tonal) { editMessage("Riding auto-reply (${langLabel(store.replyLanguage)})", store.replyTemplate(true)) { Store(this@MainActivity).setReplyTemplate(true, store.replyLanguage, it) } })
        })

        // One card per non-office place (office is covered above), no duplicates by label.
        val seen = HashSet<String>()
        for (pl in store.places()) {
            if (pl.type == "office" || !seen.add(pl.label.lowercase())) continue
            col.addView(card {
                addView(text("At ${pl.label}", Style.titleMedium, Color.onSurface, true))
                addView(spacer(4))
                addView(text(pl.customReply.ifBlank { store.replyTemplate(false) }, Style.bodyLarge, Color.onSurface))
                addView(spacer(12))
                addView(btn("Edit ${pl.label} message", BtnKind.tonal) {
                    editMessage("At ${pl.label}", pl.customReply.ifBlank { store.replyTemplate(false) }) { v ->
                        Store(this@MainActivity).upsertPlace(pl.copy(customReply = v))
                    }
                })
            })
        }

        if (Sims.count(this) >= 2) {
            col.addView(section("Agent SIM"))
            col.addView(card {
                addView(text("Which SIM should Relay use?", Style.titleMedium, Color.onSurface, true))
                addView(spacer(4))
                addView(text(if (store.simSubId < 0) "Screens calls from all SIMs and sends auto-replies from the phone's default SIM." else "Screens calls from all SIMs and sends auto-replies from ${Sims.labelFor(this@MainActivity, store.simSubId)}.", Style.bodyMedium, Color.onSurfaceVariant))
                addView(spacer(12))
                addView(btn("Choose SIM", BtnKind.outlined) { chooseSim() })
            })
        }

        col.addView(section("Recent messages"))
        val msgs = events().filter { it.optString("type") == "reply" || it.optString("type") == "sent" || it.optString("type") == "failed" }.reversed()
        if (msgs.isEmpty()) {
            col.addView(card { addView(text("No messages yet.", Style.bodyMedium, Color.onSurfaceVariant)) })
            return
        }
        col.addView(text("${msgs.size} message(s) · only important and delivery replies notify you", Style.bodyMedium, Color.onSurfaceVariant))
        for (e in msgs) {
            val sent = e.optString("type") == "sent"
            val failed = e.optString("type") == "failed"
            val label = e.optString("label").lowercase()
            val (bg, fg, tag) = when {
                failed -> Triple(M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer, "Not sent")
                sent -> Triple(M3.attr.colorSecondaryContainer, M3.attr.colorOnSecondaryContainer, "Auto-reply")
                label == "important" -> Triple(M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer, "Important")
                label == "delivery" -> Triple(M3.attr.colorSecondaryContainer, M3.attr.colorOnSecondaryContainer, "Delivery")
                label == "spam" -> Triple(M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant, "Spam")
                else -> Triple(M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer, if (label.isBlank()) "Reply" else label)
            }
            val number = e.optString("number", "unknown")
            val name = ContactNames.nameFor(this, number)
            val key = "${e.optLong("t")}|$number|${e.optString("type")}|${e.optString("text").hashCode()}"
            val expanded = key in expandedMessages
            col.addView(card {
                isClickable = true
                isFocusable = true
                addView(row {
                    addView(text(name ?: number, Style.titleMedium, Color.onSurface, true), lp(1f))
                    addView(chip(tag, bg, fg))
                }.apply { gravity = Gravity.CENTER_VERTICAL })
                val top = spacer(8)
                val body = text(e.optString("text", ""), Style.bodyLarge, Color.onSurface)
                val mid = spacer(4)
                val meta = text(if (name != null) "$number A� ${hhmm(e.optLong("t"))}" else hhmm(e.optLong("t")), Style.bodySmall, Color.onSurfaceVariant)
                val detailVis = if (expanded) View.VISIBLE else View.GONE
                top.visibility = detailVis; body.visibility = detailVis; mid.visibility = detailVis; meta.visibility = detailVis
                addView(top); addView(body); addView(mid); addView(meta)
                setOnClickListener {
                    val show = if (key in expandedMessages) { expandedMessages.remove(key); false } else { expandedMessages.add(key); true }
                    val v = if (show) View.VISIBLE else View.GONE
                    top.visibility = v; body.visibility = v; mid.visibility = v; meta.visibility = v
                }
            })
        }
    }

    private fun editMessage(title: String, current: String, onSave: (String) -> Unit) {
        val input = TextInputEditText(this).apply { setText(current); minLines = 4; gravity = Gravity.TOP or Gravity.START; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        val layout = TextInputLayout(this).apply { addView(input) }
        val box = FrameLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(layout) }
        MaterialAlertDialogBuilder(this).setTitle(title).setView(box).setPositiveButton("Save") { _, _ -> onSave(input.text?.toString()?.trim().orEmpty()); render() }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseSim() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) { phonePerm.launch(Manifest.permission.READ_PHONE_STATE); return }
        showSimDialog()
    }

    private fun showSimDialog() {
        val sims = Sims.list(this)
        if (sims.isEmpty()) { Toast.makeText(this, "No SIM information available", Toast.LENGTH_SHORT).show(); return }
        val labels = ArrayList<String>().apply { add("Default SIM"); sims.forEach { add(it.label) } }
        val ids = ArrayList<Int>().apply { add(-1); sims.forEach { add(it.subId) } }
        val checked = ids.indexOf(Store(this).simSubId).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this).setTitle("Send auto-replies from").setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which -> Store(this).simSubId = ids[which]; dialog.dismiss(); render() }.setNegativeButton("Cancel", null).show()
    }

    private fun setRiding(on: Boolean) {
        Store(this).ridingEnabled = on
        if (on) { if (Riding.hasPermission(this)) Riding.register(this) else ridingPerm.launch(Manifest.permission.ACTIVITY_RECOGNITION) } else Riding.unregister(this)
    }

    private fun correctRide(riding: Boolean) {
        RideLearner.label(this, riding)
        render()
    }

    private fun renderAgent(col: LinearLayout) {
        val store = Store(this)

        col.addView(section("What the agent handles"))
        col.addView(card {
            addView(switchRow("Handle calls", "Reject and auto-message unknown callers", store.agentCalls) { store.agentCalls = it })
            addView(dividerH())
            addView(switchRow("Handle SMS replies", "Analyze replies and alert you about important ones", store.agentMessages) { store.agentMessages = it })
            addView(dividerH())
            addView(switchRow("Auto-detect bike rides", "Screen calls and reply while you cycle", store.ridingEnabled) { setRiding(it) })
        })

        val rideSnap = RideLearner.snapshot(this)
        col.addView(section("Ride detection"))
        col.addView(card {
            // Confidence indicator
            val pct = rideSnap.confidence
            addView(row {
                addView(text(if (store.riding) "Riding right now" else "Not riding", Style.titleMedium, Color.onSurface, true), lp(1f))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    addView(LinearProgressIndicator(this@MainActivity).apply {
                        setMax(100)
                        setProgressCompat(pct, false)
                        setIndicatorColor(c(if (store.riding) M3.attr.colorTertiary else M3.attr.colorPrimary))
                        setTrackColor(c(M3.attr.colorSurfaceVariant))
                        setTrackCornerRadius(dp(4))
                        layoutParams = LinearLayout.LayoutParams(dp(80), dp(8))
                    })
                    addView(gap(8))
                    addView(text("$pct%", Style.labelMedium, Color.onSurfaceVariant).apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    })
                })
            }.apply { gravity = Gravity.CENTER_VERTICAL })
            addView(spacer(12))
            addView(text("Status: ${rideSnap.status}. Correct the state to help the agent learn.", Style.bodyMedium, Color.onSurfaceVariant))
            if (rideSnap.note.isNotBlank()) {
                addView(spacer(4))
                addView(text(rideSnap.note, Style.bodySmall, Color.onSurfaceVariant))
            }
            addView(spacer(12))
            addView(row {
                addView(btn("I'm riding", BtnKind.filled) { correctRide(true) }, lp(1f))
                addView(gap(8))
                addView(btn("Not riding", BtnKind.outlined) { correctRide(false) }, lp(1f))
            })
        })

        col.addView(section("Ride learning"))
        col.addView(card {
            addView(switchRow("Learn from my rides", "Stored on this device only", rideSnap.enabled) { RideLearner.setEnabled(this@MainActivity, it); render() })
            addView(dividerH())
            addView(switchRow("Remember rough start and end areas", "About 1 km cells, never a full GPS trail", rideSnap.cells) { RideLearner.setCells(this@MainActivity, it); render() })
            addView(dividerH())
            val ev = rideSnap.accuracy?.let { "Accuracy ${(it * 100).roundToInt()}% on ${rideSnap.evalN} held-out samples" }
                ?: "Not enough samples to measure accuracy yet"
            addView(text("${rideSnap.samples} samples (${rideSnap.fromYou} from you, ${rideSnap.auto} automatic), ${rideSnap.sessions} rides.", Style.bodyMedium, Color.onSurfaceVariant))
            addView(spacer(4))
            addView(text(ev, Style.bodyMedium, Color.onSurfaceVariant))
            addView(spacer(12))
            addView(row {
                addView(btn("Clear ride learning", BtnKind.outlined) {
                    RideLearner.clearAll(this@MainActivity)
                    render()
                }, lp(1f))
            })
        })

        val patterns = RideLearner.patterns(this)
        col.addView(card {
            addView(text("What the agent has learned", Style.titleMedium, Color.onSurface, true))
            addView(spacer(4))
            addView(text(
                if (patterns.ready) patterns.text
                else "Ride ${patterns.ridesNeeded} more time(s) to see your patterns.",
                Style.bodyMedium, Color.onSurfaceVariant
            ))
        })

        // After-ride confirmation: ask only after the trip ended.
        val pending = RideLearner.pendingSession(this)
        if (pending != null) {
            val modes = listOf("cycle", "bike", "auto", "car", "bus")
            val chosen = pendingRideMode ?: pending.suggestedMode ?: modes.first()
            col.addView(section("Trip finished"))
            col.addView(card(tonal = true) {
                val mins = (pending.durMs / 60000.0).roundToInt()
                val km = pending.distM / 1000.0
                val kmh = (pending.avgV * 3.6).roundToInt()
                addView(text("$mins min, ${String.format(Locale.US, "%.1f", km)} km, avg $kmh km/h. Was this a ride?", Style.titleMedium, Color.onSurface, true))
                addView(spacer(10))
                val chipRow = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                for (m in modes) {
                    val selected = m == chosen
                    val b = btn(m, if (selected) BtnKind.filled else BtnKind.outlined) {
                        pendingRideMode = m
                        render()
                    }
                    b.text = m.replaceFirstChar { it.uppercase() }
                    b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                    b.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = dp(0) }
                    chipRow.addView(b)
                    if (m != modes.last()) chipRow.addView(gap(6))
                }
                addView(chipRow)
                addView(spacer(10))
                addView(row {
                    addView(btn("Yes, it was a ride", BtnKind.filled) {
                        RideLearner.confirmSession(this@MainActivity, pending.id, true, pendingRideMode ?: pending.suggestedMode ?: "bike")
                        pendingRideMode = null
                        render()
                    }, lp(1f))
                    addView(gap(8))
                    addView(btn("No, not a ride", BtnKind.outlined) {
                        RideLearner.confirmSession(this@MainActivity, pending.id, false, null)
                        pendingRideMode = null
                        render()
                    }, lp(1f))
                })
            })
        }

        val examples = runCatching { JSONArray(store.examplesJson()) }.getOrDefault(JSONArray())
        val n = examples.length()
        col.addView(section("Learning"))
        col.addView(card {
            addView(text("$n labeled example(s) remembered", Style.titleMedium, Color.onSurface, true))
            addView(spacer(4))
            addView(text("Tap the buttons on an important notification to teach the agent, or add an example here.", Style.bodyMedium, Color.onSurfaceVariant))
            if (n > 0) {
                addView(spacer(10))
                for (i in n - 1 downTo maxOf(0, n - 4)) {
                    val ex = examples.optJSONObject(i) ?: continue
                    val textEx = ex.optString("text").replace('\n', ' ').take(80)
                    val label = ex.optString("label")
                    val (bg, fg, tag) = when (label) {
                        "important" -> Triple(M3.attr.colorErrorContainer, M3.attr.colorOnErrorContainer, "Important")
                        "spam" -> Triple(M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant, "Spam")
                        else -> Triple(M3.attr.colorTertiaryContainer, M3.attr.colorOnTertiaryContainer, "Not important")
                    }
                    addView(row {
                        addView(text(textEx, Style.bodyMedium, Color.onSurface), lp(1f))
                        addView(gap(8))
                        addView(chip(tag, bg, fg))
                    }.apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) })
                }
                if (n > 4) addView(text("... and ${n - 4} more", Style.bodySmall, Color.onSurfaceVariant))
            }
            addView(spacer(12))
            addView(row {
                addView(btn("Teach an example", BtnKind.filled) { showTeachDialog() }, lp(1f))
                if (n > 0) {
                    addView(gap(8))
                    addView(btn("Clear", BtnKind.outlined) {
                        store.rawPrefs().edit().remove("examples").apply()
                        render()
                    }, lp(1f))
                }
            })
        })
    }

    private fun showTeachDialog() {
        val input = TextInputEditText(this).apply {
            hint = "Message from a caller, e.g. Please call me urgent"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
        }
        val label = arrayOf("important")
        val radios = listOf("Important" to "important", "Not important" to "routine", "Spam" to "spam")
        val group = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.HORIZONTAL }
        for ((i, r) in radios.withIndex()) {
            group.addView(android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = r.first
                textSize = 12f
                isChecked = i == 0
                tag = r.second
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(TextInputLayout(this@MainActivity).apply { addView(input) })
            addView(spacer(12))
            addView(group)
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("Teach the agent")
            .setView(box)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val t = input.text?.toString()?.trim().orEmpty()
                if (t.isBlank()) { input.error = "Write a message first"; return@setOnClickListener }
                val checked = group.checkedRadioButtonId
                val chosen = group.findViewById<android.widget.RadioButton>(checked)?.tag as? String ?: "important"
                Store(this).addExample(t, chosen)
                dlg.dismiss()
                render()
            }
        }
        dlg.show()
    }

    private fun renderSettings(col: LinearLayout) {
        val store = Store(this)
        val manual = store.locationManual

        col.addView(section("Location detection"))
        col.addView(card {
            addView(text("How should Relay know you're at a place?", Style.titleMedium, Color.onSurface, true))
            addView(spacer(4))
            addView(text("Auto uses GPS and geofences around your saved places. Manual lets you toggle it yourself.", Style.bodyMedium, Color.onSurfaceVariant))
            addView(spacer(12))
            addView(row {
                addView(btn("Auto", if (manual) BtnKind.outlined else BtnKind.filled) { setLocationManual(false) }, lp(1f))
                addView(gap(8))
                addView(btn("Manual", if (manual) BtnKind.filled else BtnKind.outlined) { setLocationManual(true) }, lp(1f))
            })
        })

        col.addView(card {
            val lat = store.lastLocLat.toDouble()
            val lng = store.lastLocLng.toDouble()
            val has = !lat.isNaN() && !lng.isNaN()
            val status = when {
                store.riding -> "Riding"
                store.atPlace -> if (manual) "At a place" else store.places().filter { it.id in store.activePlaceIds }.joinToString(", ") { it.label }.ifBlank { "At a place" }
                else -> "Away"
            }
            val active = store.atPlace || store.riding
            addView(row {
                addView(text("Live location", Style.titleMedium, Color.onSurface, true), lp(1f))
                addView(chip(status, if (active) M3.attr.colorTertiaryContainer else M3.attr.colorSurfaceVariant, if (active) M3.attr.colorOnTertiaryContainer else M3.attr.colorOnSurfaceVariant))
            }.apply { gravity = Gravity.CENTER_VERTICAL })
            addView(spacer(4))
            if (has) {
                addView(text(String.format(Locale.US, "%.5f, %.5f  •  ± %d m", lat, lng, store.lastLocAcc.toInt()), Style.bodyMedium, Color.onSurface))
                addView(text("Updated ${hhmm(store.lastLocAt)}", Style.bodySmall, Color.onSurfaceVariant))
                addView(spacer(8))
                addView(row {
                    addView(btn("Refresh", BtnKind.tonal) {
                        LocationTracker.requestFresh(this@MainActivity)
                        Toast.makeText(this@MainActivity, "Locating…", Toast.LENGTH_SHORT).show()
                    }, lp(1f))
                    addView(gap(8))
                    addView(btn("Google Maps", BtnKind.outlined) { openInMaps(lat, lng) }, lp(1f))
                })
            } else {
                addView(text("No location fix yet — tap Refresh.", Style.bodyMedium, Color.onSurfaceVariant))
                addView(btn("Refresh", BtnKind.tonal) {
                    LocationTracker.requestFresh(this@MainActivity)
                    Toast.makeText(this@MainActivity, "Locating…", Toast.LENGTH_SHORT).show()
                    render()
                })
            }
        })

        if (manual) {
            col.addView(section("Place status"))
            col.addView(card {
                addView(switchRow("I'm at a saved place", "Screen calls while this is on", store.manualAtPlace) {
                    store.manualAtPlace = it
                })
            })
        } else {
            val places = store.places()
            col.addView(section("Your places"))
            if (places.isEmpty()) {
                col.addView(card {
                    addView(text("Auto-detecting…", Style.titleMedium, Color.onSurface, true))
                    addView(spacer(4))
                    addView(text("Relay is learning Home, Office and College from where you spend time. You can also add a place now.", Style.bodyMedium, Color.onSurfaceVariant))
                })
            } else for (pl in places) {
                col.addView(card {
                    addView(row {
                        addView(textBlock {
                            addView(row {
                                addView(text(pl.label, Style.titleMedium, Color.onSurface, true))
                                addView(gap(8))
                                addView(chip(Place.typeLabel(pl.type), M3.attr.colorSecondaryContainer, M3.attr.colorOnSecondaryContainer))
                                if (pl.auto) { addView(gap(8)); addView(chip("Auto", M3.attr.colorSurfaceVariant, M3.attr.colorOnSurfaceVariant)) }
                            }.apply { gravity = Gravity.CENTER_VERTICAL })
                            addView(text(String.format(Locale.US, "%.5f, %.5f  •  %d m  •  %s", pl.lat, pl.lng, pl.radius.toInt(), Place.replyModeLabel(pl.replyMode)), Style.bodySmall, Color.onSurfaceVariant))
                        }, lp(1f))
                        addView(btn("Remove", BtnKind.text) {
                            store.removePlace(pl.id)
                            PlaceGeofence.registerAll(this@MainActivity)
                            render()
                        })
                    }.apply { gravity = Gravity.CENTER_VERTICAL })
                    addView(switchRow("Screen calls here", "Zone radius ${pl.radius.toInt()} m · ${Place.replyModeDesc(pl.replyMode)}", pl.enabled) { on ->
                        store.upsertPlace(pl.copy(enabled = on))
                        PlaceGeofence.registerAll(this@MainActivity)
                        if (on) {
                            // Enabling screening at a place also turns the agent on for calls + auto-reply.
                            store.agentCalls = true
                            requestScreeningRole()
                        }
                    })
                    addView(row {
                        addView(btn("Edit", BtnKind.outlined) { showPlaceEditor(pl, null, null) }, lp(1f))
                        addView(gap(8))
                        addView(btn("Edit zone on map", BtnKind.outlined) { pickPlaceOnMap(pl, pl.lat, pl.lng) }, lp(1f))
                    })
                })
            }
            col.addView(btn("Add place on map", BtnKind.outlined) { pickPlaceOnMap(null, null, null) })
        }

        col.addView(section("Appearance"))
        col.addView(card {
            addView(text("Theme", Style.titleMedium, Color.onSurface, true))
            addView(spacer(12))
            val mode = store.themeMode
            addView(row {
                addView(btn("System", if (mode == 0) BtnKind.filled else BtnKind.outlined) { setThemeMode(0) }, lp(1f))
                addView(gap(8))
                addView(btn("Light", if (mode == 1) BtnKind.filled else BtnKind.outlined) { setThemeMode(1) }, lp(1f))
                addView(gap(8))
                addView(btn("Dark", if (mode == 2) BtnKind.filled else BtnKind.outlined) { setThemeMode(2) }, lp(1f))
            })
        })

        col.addView(section("Reliability"))
        col.addView(card {
            val pm = getSystemService(PowerManager::class.java)
            val unrestricted = runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
            addView(row {
                addView(text("Run in background", Style.titleMedium, Color.onSurface, true), lp(1f))
                addView(chip(if (unrestricted) "Unrestricted" else "Restricted", if (unrestricted) M3.attr.colorTertiaryContainer else M3.attr.colorSurfaceVariant, if (unrestricted) M3.attr.colorOnTertiaryContainer else M3.attr.colorOnSurfaceVariant))
            }.apply { gravity = Gravity.CENTER_VERTICAL })
            addView(spacer(4))
            addView(text(if (unrestricted) "Relay can screen calls, detect places and send auto-replies in the background." else "Android may pause screening, place detection and auto-replies to save battery.", Style.bodyMedium, Color.onSurfaceVariant))
            if (!unrestricted) {
                addView(spacer(12))
                addView(btn("Allow background", BtnKind.tonal) { requestBatteryExemption() })
            }
        })

        col.addView(section("About"))
        val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        col.addView(card {
            addView(text("Relay", Style.titleMedium, Color.onSurface).apply { typeface = bowlbyTypeface })
            addView(text("Version ${pi?.versionName.orEmpty()} (${pi?.longVersionCode ?: 0})", Style.bodySmall, Color.onSurfaceVariant))
            addView(spacer(8))
            addView(text("Zero-cost call screening. Replies are classified and learned fully on-device, with no cloud backend.", Style.bodyMedium, Color.onSurfaceVariant))
        }.apply { setOnClickListener { showAbout() } })

        col.addView(section("Privacy & security"))
        col.addView(card {
            addView(switchRow("Screen protection", "", store.secureScreen) { v ->
                Store(this@MainActivity).secureScreen = v
                if (v) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            })
        })

        col.addView(section("Data"))
        col.addView(card {
            addView(text("Backup & restore", Style.titleMedium, Color.onSurface, true))
            addView(spacer(4))
            addView(text("Save places, history, messages and settings to a password-encrypted file, or bring them back.", Style.bodyMedium, Color.onSurfaceVariant))
            addView(spacer(12))
            addView(row {
                addView(btn("Back up", BtnKind.tonal) {
                    backupCreate.launch("relay-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.json")
                }, lp(1f))
                addView(gap(8))
                addView(btn("Restore", BtnKind.outlined) {
                    runCatching { backupOpen.launch(arrayOf("application/json", "text/plain", "*/*")) }
                }, lp(1f))
            })
        })
        col.addView(card {
            addView(row {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text("Reset app", Style.titleMedium, Color.onSurface, true))
                    addView(text("Permanently delete all Relay data on this device.", Style.bodySmall, Color.onSurfaceVariant))
                }, lp(1f))
                addView(gap(8))
                val danger = btn("Clear all data", BtnKind.danger) { confirmReset() }
                danger.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(danger)
            })
        })
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear all data?")
            .setMessage("Permanently delete all places, call and message history, replies, learned examples, blocklist and settings from this device? This cannot be undone.\n\nAfter clearing, Relay stops screening calls, cancels scheduled summaries and alerts, and resets to the setup screen.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear all data") { _, _ ->
                resetAllData()
                Toast.makeText(this, "All app data cleared", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun resetAllData() {
        runCatching { WorkManager.getInstance(this).cancelAllWork() }
        ContactNames.clearCache()
        Store.resetAll(this)
        runCatching { PlaceGeofence.unregisterAll(this) }
        runCatching { Riding.unregister(this) }
        recreate()
    }

    /** Branded About dialog: logo, version, GitHub link and creator. */
    private fun showAbout() {
        val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val dialog = Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

        fun infoRow(icon: Int, title: String, value: String, onClick: (() -> Unit)? = null): View {
            val r = row {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            r.addView(ImageView(this).apply {
                setImageResource(icon)
                setColorFilter(c(M3.attr.colorOnSurface))
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            })
            r.addView(gap(14))
            r.addView(textBlock {
                addView(text(title, Style.bodySmall, Color.onSurfaceVariant))
                addView(text(value, Style.bodyLarge, Color.onSurface))
            }, lp(1f))
            if (onClick != null) {
                r.isClickable = true
                val tv = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                r.setBackgroundResource(tv.resourceId)
                r.setOnClickListener { onClick() }
                r.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_navigation)
                    setColorFilter(c(M3.attr.colorTertiary))
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                })
            }
            return r
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(20))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(c(M3.attr.colorSurface))
                setStroke(dp(1), c(M3.attr.colorOutlineVariant))
            }
            addView(FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(112), dp(112))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c(M3.attr.colorPrimary)) }
                addView(agentFab(88, AgentEyes.State.TRUSTED), FrameLayout.LayoutParams(dp(88), dp(88), Gravity.CENTER))
            })
            addView(spacer(16))
            addView(text("Relay", Style.titleLarge, Color.onSurface, true))
            addView(text("Zero-cost call screening", Style.bodyMedium, Color.onSurfaceVariant))
            addView(spacer(12))
            addView(chip("Version ${pi?.versionName.orEmpty()} (${pi?.longVersionCode ?: 0})", M3.attr.colorSecondaryContainer, M3.attr.colorOnSecondaryContainer))
            addView(spacer(20))
            addView(infoRow(R.drawable.ic_github, "GitHub", "SushantAthavale/Relay") { openUrl("https://github.com/SushantAthavale/Relay") }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(infoRow(R.drawable.ic_agent, "Creator", "Sushant Athavale") { openUrl("https://github.com/SushantAthavale") }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(spacer(20))
            addView(btn("Done", BtnKind.filled) { dialog.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(content)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            val w = (resources.displayMetrics.widthPixels - dp(48)).coerceAtMost(dp(420))
            setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun setThemeMode(mode: Int) {
        Store(this).themeMode = mode
        AppCompatDelegate.setDefaultNightMode(when (mode) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        })
        render()
    }

    private fun requestBatteryExemption() {
        val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        runCatching { startActivity(i) }.onFailure {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { Toast.makeText(this, "Battery settings not available", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun setLocationManual(manual: Boolean) {
        val store = Store(this)
        store.locationManual = manual
        if (manual) {
            PlaceGeofence.unregisterAll(this)
            PlaceSampler.cancel(this)
        } else {
            PlaceGeofence.registerAll(this)
            PlaceSampler.schedule(this)
        }
        render()
    }

    // ---- data ---------------------------------------------------------------

    private fun events(): List<JSONObject> = runCatching { val a = JSONArray(Store(this).eventsJson()); (0 until a.length()).map { a.getJSONObject(it) } }.getOrDefault(emptyList())
    private fun hhmm(t: Long) = if (t <= 0) "" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
    private fun stamp(t: Long): String {
        if (t <= 0) return ""
        val f = if (t >= todayStart()) "HH:mm" else "d MMM, HH:mm"
        return SimpleDateFormat(f, Locale.getDefault()).format(Date(t))
    }
    private fun todayStart(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // ---- design tokens & view helpers --------------------------------------

    private enum class Style { titleLarge, titleMedium, bodyLarge, bodyMedium, bodySmall, labelSmall, labelMedium, labelLarge }
    private enum class Color { onSurface, onSurfaceVariant, onPrimaryContainer, onSecondaryContainer, onTertiaryContainer, onErrorContainer, colorPrimaryContainer, colorSecondaryContainer, colorTertiaryContainer, colorErrorContainer, colorSurfaceVariant, colorOutline, colorOutlineVariant, colorSurface, colorPrimary, colorTertiary, colorOnPrimary, colorOnSecondary, colorOnTertiary }
    private enum class BtnKind { filled, inverse, tonal, outlined, text, danger }
    private fun text(s: String, style: Style = Style.bodyMedium, color: Color = Color.onSurface, bold: Boolean = false): TextView = TextView(this).apply {
        text = s
        setTextAppearance(this@MainActivity, when (style) {
            Style.titleLarge -> M3.style.TextAppearance_Material3_TitleLarge
            Style.titleMedium -> M3.style.TextAppearance_Material3_TitleMedium
            Style.bodyLarge -> M3.style.TextAppearance_Material3_BodyLarge
            Style.bodyMedium -> M3.style.TextAppearance_Material3_BodyMedium
            Style.bodySmall -> M3.style.TextAppearance_Material3_BodySmall
            Style.labelSmall -> M3.style.TextAppearance_Material3_LabelSmall
            Style.labelMedium -> M3.style.TextAppearance_Material3_LabelMedium
            Style.labelLarge -> M3.style.TextAppearance_Material3_LabelLarge
        })
        setTextColor(c(when (color) {
            Color.onSurface -> M3.attr.colorOnSurface
            Color.onSurfaceVariant -> M3.attr.colorOnSurfaceVariant
            Color.onPrimaryContainer -> M3.attr.colorOnPrimaryContainer
            Color.onSecondaryContainer -> M3.attr.colorOnSecondaryContainer
            Color.onTertiaryContainer -> M3.attr.colorOnTertiaryContainer
            Color.onErrorContainer -> M3.attr.colorOnErrorContainer
            Color.colorPrimaryContainer -> M3.attr.colorPrimaryContainer
            Color.colorSecondaryContainer -> M3.attr.colorSecondaryContainer
            Color.colorTertiaryContainer -> M3.attr.colorTertiaryContainer
            Color.colorErrorContainer -> M3.attr.colorErrorContainer
            Color.colorSurfaceVariant -> M3.attr.colorSurfaceVariant
            Color.colorOutline -> M3.attr.colorOutline
            Color.colorOutlineVariant -> M3.attr.colorOutlineVariant
            Color.colorSurface -> M3.attr.colorSurface
            Color.colorPrimary -> M3.attr.colorPrimary
            Color.colorTertiary -> M3.attr.colorTertiary
            Color.colorOnPrimary -> M3.attr.colorOnPrimary
            Color.colorOnSecondary -> M3.attr.colorOnSecondary
            Color.colorOnTertiary -> M3.attr.colorOnTertiary
        }))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    private fun section(s: String) = text(s, Style.titleMedium, Color.onSurface, true).apply { setPadding(0, dp(24), 0, dp(10)) }
    private fun spacer(h: Int = 8) = View(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h)) }
    private fun gap(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(w), 1) }
    private fun dividerH() = View(this).apply { setBackgroundColor(c(M3.attr.colorOutlineVariant)); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(8); bottomMargin = dp(8) } }
    private fun dividerV() = View(this).apply { setBackgroundColor(c(M3.attr.colorOutlineVariant)); layoutParams = LinearLayout.LayoutParams(dp(1), dp(40)).apply { leftMargin = dp(8); rightMargin = dp(8) } }
    private fun lp(weight: Float): LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply { this.weight = weight }

    private fun card(tonal: Boolean = false, block: LinearLayout.() -> Unit): MaterialCardView {
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(16)); block() }
        return MaterialCardView(this).apply {
            radius = dp(20).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = c(M3.attr.colorOutlineVariant)
            setCardBackgroundColor(c(if (tonal) M3.attr.colorSurfaceContainerHigh else M3.attr.colorSurface))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            addView(inner)
        }
    }
    private fun agentFab(size: Int, context: AgentEyes.State = AgentEyes.State.IDLE): View {
        val tint = c(M3.attr.colorOnPrimary)
        val eyes = ImageView(this).apply {
            setColorFilter(tint)
        }
        AgentEyes.register(this, eyes, context)
        scheduleBlink(eyes, context)
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            val ring = android.graphics.Color.argb((255 * 0.14f).toInt(), android.graphics.Color.red(tint), android.graphics.Color.green(tint), android.graphics.Color.blue(tint))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c(M3.attr.colorPrimary))
                setStroke(dp(1), ring)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { AgentEyes.previewNext(this@MainActivity) }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.logo_body_white)
                setColorFilter(tint)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(eyes, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
    }

    private fun scheduleBlink(eyes: ImageView, context: AgentEyes.State) {
        // Reduce Motion: keep the active expression still, no blink and no transitions.
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val blink = object : Runnable {
            override fun run() {
                eyes.setImageResource(R.drawable.eyes_white_sleepy)
                eyes.postDelayed({
                    // Restore whatever expression is active now, not the one from build time.
                    eyes.setImageResource(AgentEyes.shownRes(this@MainActivity, context))
                    eyes.postDelayed(this, (2800..5200).random().toLong())
                }, 110)
            }
        }
        eyes.postDelayed(blink, (1800..3500).random().toLong())
        eyes.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(blink) }
        })
    }

    private fun hero(block: LinearLayout.() -> Unit): MaterialCardView {        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20)); block() }
        return MaterialCardView(this).apply {
            radius = dp(24).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(c(M3.attr.colorPrimary))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            addView(inner)
        }
    }
    private fun row(marginBottom: Int = 0, block: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; block(); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(marginBottom) } }
    private fun textBlock(block: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), 0); block(); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
    private fun iconCircle(res: Int): View {
        val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c(M3.attr.colorSurfaceContainerHigh)) }
        return ImageView(this).apply { setImageResource(res); setColorFilter(c(M3.attr.colorOnSurface)); setPadding(dp(11), dp(11), dp(11), dp(11)); background = bg; layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) }
    }
    private fun avatar(name: String): View {
        val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c(M3.attr.colorSecondaryContainer)) }
        return TextView(this).apply { text = name.trim().firstOrNull()?.uppercase() ?: "?"; setTextAppearance(M3.style.TextAppearance_Material3_TitleMedium); setTextColor(c(M3.attr.colorOnSecondaryContainer)); gravity = Gravity.CENTER; background = bg; layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) }
    }
    private fun chip(label: String, bgAttr: Int, fgAttr: Int): TextView {
        val bg = GradientDrawable().apply { cornerRadius = dp(100).toFloat(); setColor(c(bgAttr)) }
        return TextView(this).apply { text = label; setTextAppearance(M3.style.TextAppearance_Material3_LabelMedium); setTypeface(typeface, Typeface.BOLD); setTextColor(c(fgAttr)); setPadding(dp(12), dp(6), dp(12), dp(6)); background = bg; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
    }
    private fun btn(label: String, kind: BtnKind = BtnKind.filled, onClick: (MaterialButton) -> Unit): MaterialButton = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        letterSpacing = 0f
        cornerRadius = dp(if (kind == BtnKind.inverse) 24 else 16)
        when (kind) {
            BtnKind.filled -> {}
            BtnKind.inverse -> { backgroundTintList = ColorStateList.valueOf(c(M3.attr.colorOnPrimary)); setTextColor(c(M3.attr.colorPrimary)) }
            BtnKind.tonal -> { backgroundTintList = ColorStateList.valueOf(c(M3.attr.colorSurfaceVariant)); setTextColor(c(M3.attr.colorOnSurface)) }
            BtnKind.outlined -> { backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT); setStrokeColor(ColorStateList.valueOf(c(M3.attr.colorOutline))); strokeWidth = dp(1); setTextColor(c(M3.attr.colorOnSurface)); elevation = 0f }
            BtnKind.text -> { backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT); setTextColor(c(M3.attr.colorOnSurface)); elevation = 0f; minWidth = 0; setInsetTop(0); setInsetBottom(0); setPadding(dp(8), dp(8), dp(8), dp(8)) }
            BtnKind.danger -> { backgroundTintList = ColorStateList.valueOf(c(M3.attr.colorError)); setTextColor(c(M3.attr.colorOnError)); elevation = 0f }
        }
        setOnClickListener { onClick(this) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (kind == BtnKind.text) 0 else 8) }
    }
    private fun switchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
        if (subtitle.isBlank()) {
            row.addView(text(title, Style.bodyLarge, Color.onSurface), lp(1f))
        } else {
            row.addView(textBlock {
                addView(text(title, Style.titleMedium, Color.onSurface, true))
                addView(text(subtitle, Style.bodySmall, Color.onSurfaceVariant))
            }, lp(1f))
        }
        val sw = SwitchCompat(this).apply { isChecked = checked; jumpDrawablesToCurrentState(); setOnCheckedChangeListener { _, v -> onChange(v) } }
        row.addView(sw)
        row.isClickable = true
        row.setOnClickListener { sw.toggle() }
        return row
    }

    // ---- actions ------------------------------------------------------------

    private fun shareSummary(title: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share summary"))
    }

    private fun openInMaps(lat: Double, lng: Double) {
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f", lat, lng, lat, lng)))
        runCatching { startActivity(geo) }.onFailure {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", lat, lng)))
            runCatching { startActivity(web) }.onFailure { Toast.makeText(this, "No maps app found", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun pickPlaceOnMap(existing: Place?, lat: Double?, lng: Double?) {
        pendingPlaceId = existing?.id
        val i = Intent(this, MapPickerActivity::class.java)
        if (existing != null) {
            i.putExtra("placeId", existing.id)
            i.putExtra("radius", existing.radius.toDouble())
        }
        if (lat != null && lng != null) {
            i.putExtra("lat", lat)
            i.putExtra("lng", lng)
        }
        mapPicker.launch(i)
    }

    private fun showPlaceEditor(existing: Place?, lat: Double?, lng: Double?, radius: Float? = null) {
        val pLat = existing?.lat ?: lat ?: return
        val pLng = existing?.lng ?: lng ?: return
        val store = Store(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }

        val labelInput = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setText(existing?.label ?: "")
        }
        col.addView(TextInputLayout(this).apply { hint = "Place name"; addView(labelInput) })
        col.addView(text("Type", Style.labelLarge, Color.onSurfaceVariant).apply { setPadding(0, dp(14), 0, dp(2)) })

        val types = Place.TYPES
        val currentType = existing?.type ?: "other"
        val radios = types.map { t ->
            RadioButton(this).apply {
                id = View.generateViewId()
                text = Place.typeLabel(t)
                isChecked = t == currentType
            }
        }
        val group = RadioGroup(this)
        radios.forEach { group.addView(it) }
        col.addView(group)

        col.addView(text("When a call is screened here", Style.labelLarge, Color.onSurfaceVariant).apply { setPadding(0, dp(14), 0, dp(2)) })
        val modes = Place.REPLY_MODES
        val currentMode = existing?.replyMode ?: Place.MODE_BOTH
        val modeRadios = modes.map { m ->
            RadioButton(this).apply {
                id = View.generateViewId()
                text = Place.replyModeLabel(m)
                isChecked = m == currentMode
            }
        }
        val modeGroup = RadioGroup(this)
        modeRadios.forEach { modeGroup.addView(it) }
        col.addView(modeGroup)
        val modeDesc = text(Place.replyModeDesc(currentMode), Style.bodySmall, Color.onSurfaceVariant)
        col.addView(modeDesc)
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            val i = modeRadios.indexOfFirst { it.id == checkedId }
            if (i >= 0) modeDesc.text = Place.replyModeDesc(modes[i])
        }

        val pRadius = (existing?.radius ?: radius ?: Place.DEFAULT_RADIUS).coerceIn(Place.MIN_RADIUS, Place.MAX_RADIUS)
        col.addView(text(String.format(Locale.US, "%.5f, %.5f  •  %d m zone", pLat, pLng, pRadius.toInt()), Style.bodySmall, Color.onSurfaceVariant).apply { setPadding(0, dp(10), 0, 0) })
        col.addView(text("Resize the zone on the map after saving (Edit on map).", Style.bodySmall, Color.onSurfaceVariant))

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Add place" else "Edit place")
            .setView(ScrollView(this).apply { addView(col) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val type = types.getOrElse(radios.indexOfFirst { it.isChecked }) { "other" }
                val mode = modes.getOrElse(modeRadios.indexOfFirst { it.isChecked }) { Place.MODE_BOTH }
                val name = labelInput.text?.toString()?.trim().orEmpty().ifBlank { Place.typeLabel(type) }
                val id = existing?.id ?: ("place_" + System.currentTimeMillis())
                val pl = Place(
                    id = id, label = name, type = type, lat = pLat, lng = pLng,
                    radius = pRadius,
                    enabled = existing?.enabled ?: true,
                    auto = false,
                    replyMode = mode)
                store.upsertPlace(pl)
                PlaceGeofence.registerAll(this)
                render()
                Toast.makeText(this, "${pl.label} saved", Toast.LENGTH_SHORT).show()
            }
            .show()
    }
    private fun requestScreeningRole() { val rm = getSystemService(RoleManager::class.java); if (!rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) role.launch(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)) }
    private fun syncStarredContacts() { val nums = mutableSetOf<String>(); try { contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), "${ContactsContract.Contacts.STARRED}=1", null, null)?.use { while (it.moveToNext()) nums += it.getString(0) } } catch (_: SecurityException) {}; Store(this).setAllowed(nums) }
    private fun promptForNameIfNeeded() {
        if (isFinishing || isDestroyed) return
        val store = Store(this)
        if (store.userName.trim().isNotBlank()) return
        val dialog = Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val input = TextInputEditText(this).apply {
            setSingleLine(true)
            setTypeface(montserratBold, Typeface.BOLD)
            setTextColor(c(M3.attr.colorOnSurface))
        }
        val box = TextInputLayout(this).apply {
            hint = "Your name"
            addView(input)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(c(M3.attr.colorSurface))
                setStroke(dp(1), c(M3.attr.colorOutlineVariant))
            }
            addView(FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(104), dp(104))
                addView(agentFab(88, AgentEyes.State.TRUSTED), FrameLayout.LayoutParams(dp(88), dp(88), Gravity.CENTER))
            })
            addView(spacer(14))
            addView(text("What should we call you?", Style.titleLarge, Color.onSurface).apply {
                typeface = montserratBold
                gravity = Gravity.CENTER
            })
            addView(spacer(6))
            addView(text("Asked only once, during setup. Used for your home greeting.", Style.bodySmall, Color.onSurfaceVariant).apply {
                gravity = Gravity.CENTER
            })
            addView(spacer(18))
            addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(spacer(18))
            addView(btn("Save", BtnKind.filled) {
                val name = input.text?.toString().orEmpty().trim()
                if (name.isBlank()) {
                    box.error = "Enter your name"
                    return@btn
                }
                store.userName = name
                dialog.dismiss()
                render()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(content)
        dialog.setCancelable(false)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            val w = (resources.displayMetrics.widthPixels - dp(48)).coerceAtMost(dp(420))
            setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
    }

}
