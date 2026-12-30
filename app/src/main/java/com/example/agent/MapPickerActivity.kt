package com.example.agent

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.location.Location
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread
import com.google.android.material.R as M3

/**
 * Free OpenStreetMap picker. Tap the map to drop a pin, tap a saved place's
 * zone (or pin) to edit it, then resize the zone live with the slider or by
 * dragging the handle on the circle. Returns lat/lng/radius (and placeId when
 * an existing place was edited).
 */
class MapPickerActivity : AppCompatActivity() {
    private lateinit var map: MapView
    private lateinit var marker: Marker
    private lateinit var handleMarker: Marker
    private lateinit var radiusCircle: Polygon
    private lateinit var myLocation: MyLocationNewOverlay
    private lateinit var addressLabel: TextView
    private lateinit var coordLabel: TextView
    private lateinit var zoneLabel: TextView
    private lateinit var radiusValue: TextView
    private lateinit var radiusSlider: SeekBar
    private lateinit var sliderBox: LinearLayout
    private lateinit var attributionLabel: TextView
    private lateinit var useButton: MaterialButton
    private lateinit var layerButton: ImageButton
    private lateinit var searchField: EditText
    private lateinit var searchProgress: ProgressBar
    private var chosen: GeoPoint? = null
    private var radiusM = Place.DEFAULT_RADIUS.toDouble()
    private var editPlace: Place? = null
    private var userPicked = false
    private var satellite = false
    private var searchSeq = 0
    private var mapAnimator: ValueAnimator? = null
    private var mapAnimSeq = 0
    private val handler = Handler(Looper.getMainLooper())
    private var geocodeSeq = 0
    private var geocodeTask: Runnable? = null
    private val savedOverlays = ArrayList<Overlay>()
    private var dragOverlay: Overlay? = null

    private val imagerySource = object : OnlineTileSourceBase(
        "EsriWorldImagery", 0, 19, 256, "",
        arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"),
        "Imagery (c) Esri, Maxar, Earthstar Geographics"
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String =
            baseUrl + MapTileIndex.getZoom(pMapTileIndex) + "/" + MapTileIndex.getY(pMapTileIndex) + "/" + MapTileIndex.getX(pMapTileIndex)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun attrColor(attr: Int): Int {
        val tv = android.util.TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    }
    private fun rounded(color: Int, radiusDp: Int, strokeDp: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }

    private fun ripple(content: Drawable?, mask: Drawable?): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(attrColor(android.R.attr.colorControlHighlight)), content, mask)

    private fun ripple(content: GradientDrawable): RippleDrawable {
        val mask = GradientDrawable().apply { cornerRadius = content.cornerRadius; setColor(android.graphics.Color.WHITE) }
        return ripple(content, mask)
    }

    private fun circleButton(iconRes: Int, desc: String, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            contentDescription = desc
            imageTintList = ColorStateList.valueOf(attrColor(M3.attr.colorOnSurface))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(0, 0, 0, 0)
            background = ripple(rounded(attrColor(M3.attr.colorSurface), 24, 1, attrColor(M3.attr.colorOutlineVariant)))
            elevation = 0f
            setOnClickListener { onClick() }
        }

    private fun plainIconButton(iconRes: Int, desc: String, radiusDp: Int, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            contentDescription = desc
            imageTintList = ColorStateList.valueOf(attrColor(M3.attr.colorOnSurface))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(0, 0, 0, 0)
            background = ripple(null, rounded(android.graphics.Color.WHITE, radiusDp))
            setOnClickListener { onClick() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cfg = Configuration.getInstance()
        cfg.userAgentValue = "RelayAgent/1.0 (com.example.agent)"
        cfg.osmdroidBasePath = File(filesDir, "osmdroid")
        cfg.osmdroidTileCache = File(filesDir, "osmdroid/tiles")
        cfg.tileFileSystemCacheMaxBytes = 128L * 1024 * 1024
        cfg.tileFileSystemCacheTrimBytes = 110L * 1024 * 1024
        cfg.setExpirationOverrideDuration(30L * 24 * 60 * 60 * 1000)

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            setTilesScaledToDpi(true)
            setBuiltInZoomControls(false)
            setMinZoomLevel(3.0)
            setMaxZoomLevel(19.0)
            controller.setZoom(3.0)
            controller.setCenter(GeoPoint(20.0, 0.0))
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(attrColor(android.R.attr.colorBackground))
        }
        root.addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val surface = attrColor(M3.attr.colorSurface)
        val ink = attrColor(M3.attr.colorOnSurface)
        val muted = attrColor(M3.attr.colorOnSurfaceVariant)
        val hairline = attrColor(M3.attr.colorOutlineVariant)

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(circleButton(R.drawable.ic_arrow_back, "Back") { finish() }, LinearLayout.LayoutParams(dp(48), dp(48)))

        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ripple(rounded(attrColor(M3.attr.colorSurfaceVariant), 28))
            elevation = 0f
            setPadding(dp(16), 0, dp(12), 0)
        }
        searchBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(muted)
        }, LinearLayout.LayoutParams(dp(18), dp(18)))
        searchField = EditText(this).apply {
            hint = "Search address or place"
            setTextAppearance(M3.style.TextAppearance_Material3_BodyLarge)
            setTextColor(ink)
            setHintTextColor(muted)
            background = null
            setPadding(dp(8), 0, dp(4), 0)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    searchPlace(text.toString().trim())
                    true
                } else false
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_UP) {
                    searchPlace(text.toString().trim())
                    true
                } else false
            }
        }
        searchBox.addView(searchField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        searchProgress = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = ColorStateList.valueOf(attrColor(M3.attr.colorPrimary))
            visibility = View.GONE
        }
        searchBox.addView(searchProgress, LinearLayout.LayoutParams(dp(16), dp(16)))
        topRow.addView(searchBox, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })

        layerButton = circleButton(R.drawable.ic_layers, "Show satellite imagery") { satellite = !satellite; applyLayer() }
        topRow.addView(layerButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })

        root.addView(topRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            topMargin = dp(12); marginStart = dp(16); marginEnd = dp(16)
        })

        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        rail.addView(circleButton(R.drawable.ic_my_location, "My location") { locateOnce(force = true) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        rail.addView(circleButton(R.drawable.ic_navigation, "Open in Google Maps") { openLiveInGoogleMaps() }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { topMargin = dp(8) })

        val zoomBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 16, 1, hairline)
            clipToOutline = true
            elevation = 0f
        }
        zoomBox.addView(plainIconButton(R.drawable.ic_add, "Zoom in", 16) { map.controller.zoomIn() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        zoomBox.addView(View(this).apply { setBackgroundColor(hairline) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        zoomBox.addView(plainIconButton(R.drawable.ic_remove, "Zoom out", 16) { map.controller.zoomOut() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        rail.addView(zoomBox, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        root.addView(rail, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(72); marginEnd = dp(16)
        })

        val sheet = MaterialCardView(this).apply {
            radius = dp(24).toFloat()
            setCardBackgroundColor(surface)
            strokeColor = hairline
            strokeWidth = dp(1)
            cardElevation = 0f
            setContentPadding(dp(20), dp(16), dp(20), dp(16))
            isClickable = false
            isFocusable = false
        }
        val sheetBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addressLabel = TextView(this).apply {
            text = "Tap the map or a saved zone"
            setTextAppearance(M3.style.TextAppearance_Material3_TitleMedium)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        sheetBody.addView(addressLabel)

        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        coordLabel = TextView(this).apply {
            text = "No location selected"
            setTextAppearance(M3.style.TextAppearance_Material3_BodySmall)
            setTextColor(muted)
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
        }
        meta.addView(coordLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val zone = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        zone.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_zone)
            imageTintList = ColorStateList.valueOf(ink)
        }, LinearLayout.LayoutParams(dp(14), dp(14)))
        zoneLabel = TextView(this).apply {
            text = "${Place.DEFAULT_RADIUS.toInt()} m zone"
            setTextAppearance(M3.style.TextAppearance_Material3_BodySmall)
            setTextColor(muted)
            setPadding(dp(4), 0, 0, 0)
        }
        zone.addView(zoneLabel)
        meta.addView(zone, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sheetBody.addView(meta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        // Live zone-radius editor: slider + on-map drag handle (both update the circle as you go).
        sliderBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val radiusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        radiusRow.addView(TextView(this).apply {
            text = "Zone radius"
            setTextAppearance(M3.style.TextAppearance_Material3_BodySmall)
            setTextColor(muted)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        radiusValue = TextView(this).apply {
            text = "${Place.DEFAULT_RADIUS.toInt()} m"
            setTextAppearance(M3.style.TextAppearance_Material3_BodySmall)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
        }
        radiusRow.addView(radiusValue)
        sliderBox.addView(radiusRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        radiusSlider = SeekBar(this).apply {
            max = ((Place.MAX_RADIUS - Place.MIN_RADIUS) / Place.RADIUS_STEP).toInt()
            splitTrack = false
            progressTintList = ColorStateList.valueOf(ink)
            thumbTintList = ColorStateList.valueOf(ink)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) setRadius((Place.MIN_RADIUS + progress * Place.RADIUS_STEP).toDouble())
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        sliderBox.addView(radiusSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        sheetBody.addView(sliderBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        useButton = MaterialButton(this).apply {
            text = "Use this location"
            textSize = 15f
            isAllCaps = false
            letterSpacing = 0f
            isEnabled = false
            cornerRadius = dp(16)
            setInsetTop(0)
            setInsetBottom(0)
            minimumHeight = 0
            minimumWidth = 0
            setOnClickListener {
                chosen?.let { p ->
                    val out = Intent().putExtra("lat", p.latitude).putExtra("lng", p.longitude).putExtra("radius", radiusM)
                    editPlace?.let { out.putExtra("placeId", it.id) }
                    setResult(RESULT_OK, out)
                    finish()
                }
            }
        }
        sheetBody.addView(useButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(12) })

        attributionLabel = TextView(this).apply {
            setTextAppearance(M3.style.TextAppearance_Material3_LabelSmall)
            setTextColor(muted)
        }
        sheetBody.addView(attributionLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        sheet.addView(sheetBody)
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = dp(16); marginStart = dp(16); marginEnd = dp(16)
        })

        setContentView(root)

        val accent = attrColor(M3.attr.colorOnSurface)
        radiusCircle = Polygon(map).apply {
            setFillColor(android.graphics.Color.argb(56, android.graphics.Color.red(accent), android.graphics.Color.green(accent), android.graphics.Color.blue(accent)))
            setStrokeColor(accent)
            setStrokeWidth(dp(2).toFloat())
        }
        marker = Marker(map).apply {
            icon = ContextCompat.getDrawable(this@MapPickerActivity, R.drawable.ic_pin)
            setAnchor(Marker.ANCHOR_BOTTOM, Marker.ANCHOR_CENTER)
            isDraggable = false
        }
        handleMarker = Marker(map).apply {
            icon = ContextCompat.getDrawable(this@MapPickerActivity, R.drawable.ic_zone_handle)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            setEnabled(false)
            setOnMarkerClickListener { _, _ -> true }
        }
        val dot = vectorBitmap(R.drawable.ic_location_dot, 22)
        myLocation = MyLocationNewOverlay(GpsMyLocationProvider(this), map).apply {
            setPersonIcon(dot)
            setDirectionIcon(dot)
            setPersonHotspot(dot.width / 2f, dot.height / 2f)
            setDirectionAnchor(0.5f, 0.5f)
        }
        map.overlays.add(radiusCircle)
        map.overlays.add(myLocation)
        map.overlays.add(marker)
        map.overlays.add(handleMarker)
        map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                if (p != null) {
                    // Tapping inside a saved zone selects that place for editing.
                    val hit = savedPlaces().firstOrNull {
                        Place.distanceMeters(p.latitude, p.longitude, it.lat, it.lng) <= it.radius
                    }
                    if (hit != null) {
                        if (hit.id != editPlace?.id) selectPlace(hit)
                    } else {
                        userPicked = true
                        setChosen(p)
                    }
                }
                if (searchField.hasFocus()) hideKeyboard()
                return true
            }
            override fun longPressHelper(p: GeoPoint?): Boolean {
                if (p != null) { userPicked = true; setChosen(p) }
                if (searchField.hasFocus()) hideKeyboard()
                return true
            }
        }))
        refreshSavedZones()

        // Dragging the round handle on the zone edge resizes the zone live.
        dragOverlay = object : Overlay() {
            private var dragging = false
            override fun onTouchEvent(event: MotionEvent, mapView: MapView): Boolean {
                val center = chosen ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val hp = Point()
                        map.projection.toPixels(handlePoint(center), hp)
                        if (Math.hypot((event.x - hp.x).toDouble(), (event.y - hp.y).toDouble()) <= dp(30)) {
                            dragging = true
                            return true
                        }
                    }
                    MotionEvent.ACTION_MOVE -> if (dragging) {
                        map.projection.fromPixels(event.x.toInt(), event.y.toInt())?.let { gp ->
                            setRadius(Place.distanceMeters(center.latitude, center.longitude, gp.latitude, gp.longitude), fitView = false)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                        dragging = false
                        fitZoneInView()
                        return true
                    }
                }
                return dragging
            }
        }
        map.overlays.add(dragOverlay)

        applyLayer()

        val startPlaceId = intent.getStringExtra("placeId")
        val startRadius = intent.getDoubleExtra("radius", Place.DEFAULT_RADIUS.toDouble())
        if (!startRadius.isNaN()) radiusM = startRadius.coerceIn(Place.MIN_RADIUS.toDouble(), Place.MAX_RADIUS.toDouble())
        val startLat = intent.getDoubleExtra("lat", Double.NaN)
        val startLng = intent.getDoubleExtra("lng", Double.NaN)
        val startPlace = if (startPlaceId != null) savedPlaces().firstOrNull { it.id == startPlaceId } else null
        if (startPlace != null) {
            selectPlace(startPlace)
        } else if (!startLat.isNaN() && !startLng.isNaN()) {
            centerOn(GeoPoint(startLat, startLng))
        } else {
            locateOnce()
        }
    }

    private fun vectorBitmap(res: Int, sizeDp: Int): Bitmap {
        val d = ContextCompat.getDrawable(this, res) ?: return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val px = dp(sizeDp)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, px, px)
        d.draw(c)
        return bmp
    }

    private fun applyLayer() {
        val hairline = attrColor(M3.attr.colorOutlineVariant)
        if (satellite) {
            map.setTileSource(imagerySource)
            attributionLabel.text = "Imagery (c) Esri, Maxar, Earthstar Geographics"
            layerButton.contentDescription = "Show map"
            layerButton.background = ripple(rounded(attrColor(M3.attr.colorPrimary), 24, 1, hairline))
            layerButton.imageTintList = ColorStateList.valueOf(attrColor(M3.attr.colorOnPrimary))
        } else {
            map.setTileSource(TileSourceFactory.MAPNIK)
            attributionLabel.text = "Map data (c) OpenStreetMap contributors"
            layerButton.contentDescription = "Show satellite imagery"
            layerButton.background = ripple(rounded(attrColor(M3.attr.colorSurface), 24, 1, hairline))
            layerButton.imageTintList = ColorStateList.valueOf(attrColor(M3.attr.colorOnSurface))
        }
        map.invalidate()
    }

    private fun savedPlaces(): List<Place> = runCatching { Store(this).places() }.getOrDefault(emptyList())

    /** Draws every other saved place's zone + pin; the place being edited uses the active circle. */
    private fun refreshSavedZones() {
        for (o in savedOverlays) map.overlays.remove(o)
        savedOverlays.clear()
        val accent = attrColor(M3.attr.colorPrimary)
        val r = android.graphics.Color.red(accent)
        val g = android.graphics.Color.green(accent)
        val b = android.graphics.Color.blue(accent)
        for (pl in savedPlaces()) {
            if (pl.id == editPlace?.id) continue
            val zone = Polygon(map).apply {
                setPoints(circlePoints(pl.lat, pl.lng, pl.radius.toDouble()))
                setFillColor(android.graphics.Color.argb(24, r, g, b))
                setStrokeColor(android.graphics.Color.argb(160, r, g, b))
                setStrokeWidth(1.5f * resources.displayMetrics.density)
            }
            val pin = Marker(map).apply {
                position = GeoPoint(pl.lat, pl.lng)
                icon = ContextCompat.getDrawable(this@MapPickerActivity, R.drawable.ic_pin)
                setAnchor(Marker.ANCHOR_BOTTOM, Marker.ANCHOR_CENTER)
            }
            pin.setOnMarkerClickListener { _, _ ->
                if (pl.id != editPlace?.id) selectPlace(pl)
                true
            }
            map.overlays.add(zone)
            map.overlays.add(pin)
            savedOverlays.add(zone)
            savedOverlays.add(pin)
        }
        // Keep the active zone, its handle and the drag overlay on top.
        for (o in listOf<Overlay>(radiusCircle, handleMarker, marker)) {
            map.overlays.remove(o)
            map.overlays.add(o)
        }
        dragOverlay?.let { d ->
            map.overlays.remove(d)
            map.overlays.add(d)
        }
        map.invalidate()
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Newest fix among the app's last stored fix and the platform's last known locations. */
    @Suppress("DEPRECATION")
    private fun bestKnown(): Location? {
        val out = ArrayList<Location>()
        runCatching {
            val s = Store(this)
            val la = s.lastLocLat.toDouble(); val ln = s.lastLocLng.toDouble()
            if (!la.isNaN() && !ln.isNaN()) out.add(Location("relay").apply {
                latitude = la; longitude = ln; time = s.lastLocAt
            })
        }
        runCatching {
            val lm = getSystemService(android.location.LocationManager::class.java)
            for (p in listOf(android.location.LocationManager.GPS_PROVIDER,
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.PASSIVE_PROVIDER)) {
                lm?.getLastKnownLocation(p)?.let { out.add(it) }
            }
        }
        return out.maxByOrNull { it.time }
    }

    private fun locateOnce(force: Boolean = false) {
        if (!hasLocationPermission()) {
            if (force) Toast.makeText(this, "Location permission needed", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            // Show the newest known fix right away, then refresh with a live fix.
            bestKnown()?.let { best ->
                if (force || !userPicked) autoCenter(GeoPoint(best.latitude, best.longitude))
            }
            val lm = getSystemService(android.location.LocationManager::class.java) ?: return
            val provider = when {
                lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) -> android.location.LocationManager.GPS_PROVIDER
                lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) -> android.location.LocationManager.NETWORK_PROVIDER
                else -> return
            }
            if (force) Toast.makeText(this, "Finding your location...", Toast.LENGTH_SHORT).show()
            lm.requestSingleUpdate(provider, object : android.location.LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (isFinishing || isDestroyed) return
                    if (force || !userPicked) autoCenter(GeoPoint(location.latitude, location.longitude))
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            }, Looper.getMainLooper())
        }
    }

    private fun openLiveInGoogleMaps() {
        val live = myLocation.myLocation?.let { GeoPoint(it.latitude, it.longitude) }
        val saved = Store(this).let { s ->
            val la = s.lastLocLat.toDouble(); val ln = s.lastLocLng.toDouble()
            if (!la.isNaN() && !ln.isNaN()) GeoPoint(la, ln) else null
        }
        val p = live ?: chosen ?: saved
        if (p == null) { Toast.makeText(this, "No location yet", Toast.LENGTH_SHORT).show(); return }
        val geo = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f", p.latitude, p.longitude, p.latitude, p.longitude)))
        runCatching { startActivity(geo) }.onFailure {
            val web = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(String.format(Locale.US, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", p.latitude, p.longitude)))
            runCatching { startActivity(web) }.onFailure { Toast.makeText(this, "No maps app found", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun centerOn(p: GeoPoint) {
        userPicked = true
        moveTo(p)
    }

    /** Auto-centering on a location fix; does not count as a manual pick. */
    private fun autoCenter(p: GeoPoint) {
        moveTo(p)
    }

    private fun moveTo(p: GeoPoint) {
        map.controller.setZoom(17.0)
        map.controller.setCenter(p)
        setChosen(p)
    }

    private fun setChosen(p: GeoPoint) {
        chosen = p
        marker.position = p
        handleMarker.setEnabled(true)
        sliderBox.visibility = View.VISIBLE
        useButton.isEnabled = true
        updateZone()
        coordLabel.text = String.format(Locale.US, "%.5f, %.5f", p.latitude, p.longitude)
        scheduleAddress(p)
        map.invalidate()
    }

    private fun handlePoint(p: GeoPoint): GeoPoint {
        val dLng = radiusM / (111320.0 * Math.cos(Math.toRadians(p.latitude)))
        return GeoPoint(p.latitude, p.longitude + dLng)
    }

    private fun setRadius(r: Double, fitView: Boolean = true) {
        radiusM = r.coerceIn(Place.MIN_RADIUS.toDouble(), Place.MAX_RADIUS.toDouble())
        updateZone()
        if (fitView) fitZoneInView()
    }

    /** Zooms out just enough to keep the whole zone (and its handle) on screen. */
    private fun fitZoneInView() {
        val fit = zoomFor(radiusM)
        if (map.zoomLevel > fit + 0.05) map.controller.setZoom(fit)
    }

    /** Live preview: circle, handle, labels and slider all follow [radiusM]. */
    private fun updateZone() {
        val p = chosen ?: return
        radiusCircle.setPoints(circlePoints(p.latitude, p.longitude, radiusM))
        handleMarker.position = handlePoint(p)
        zoneLabel.text = "${radiusM.toInt()} m zone"
        radiusValue.text = "${radiusM.toInt()} m"
        val prog = ((radiusM - Place.MIN_RADIUS) / Place.RADIUS_STEP).toInt().coerceIn(0, radiusSlider.max)
        if (radiusSlider.progress != prog) radiusSlider.progress = prog
        map.invalidate()
    }

    private fun circlePoints(lat: Double, lng: Double, radiusMeters: Double): List<GeoPoint> {
        val pts = ArrayList<GeoPoint>(65)
        val dLat = radiusMeters / 111320.0
        val dLng = radiusMeters / (111320.0 * Math.cos(Math.toRadians(lat)))
        for (i in 0..64) {
            val a = Math.toRadians(i * 360.0 / 64)
            pts.add(GeoPoint(lat + dLat * Math.sin(a), lng + dLng * Math.cos(a)))
        }
        return pts
    }

    /** Zoom that keeps a zone of this radius comfortably in view. */
    private fun zoomFor(radius: Double): Double {
        val r = radius.coerceAtLeast(Place.MIN_RADIUS.toDouble())
        return (18.0 - Math.log(r / 100.0) / Math.log(2.0)).coerceIn(14.0, 19.0)
    }

    /** Selects a saved place so its zone can be resized/moved right on the map. */
    private fun selectPlace(pl: Place) {
        editPlace = pl
        userPicked = true
        radiusM = pl.radius.toDouble().coerceIn(Place.MIN_RADIUS.toDouble(), Place.MAX_RADIUS.toDouble())
        val p = GeoPoint(pl.lat, pl.lng)
        chosen = p
        marker.position = p
        handleMarker.setEnabled(true)
        sliderBox.visibility = View.VISIBLE
        useButton.isEnabled = true
        useButton.text = "Save zone"
        geocodeTask?.let { handler.removeCallbacks(it) }
        geocodeSeq++
        setAddressText(pl.label)
        coordLabel.text = String.format(Locale.US, "%.5f, %.5f", pl.lat, pl.lng)
        updateZone()
        refreshSavedZones()
        map.controller.setZoom(zoomFor(radiusM))
        map.controller.setCenter(p)
        map.invalidate()
    }

    private fun scheduleAddress(p: GeoPoint) {
        geocodeTask?.let { handler.removeCallbacks(it) }
        val seq = ++geocodeSeq
        setAddressText("Finding address...")
        val task = Runnable {
            thread {
                val name = reverseGeocode(p.latitude, p.longitude)
                runOnUiThread {
                    if (isFinishing || isDestroyed || seq != geocodeSeq) return@runOnUiThread
                    setAddressText(name ?: "Selected location")
                }
            }
        }
        geocodeTask = task
        handler.postDelayed(task, 450)
    }

    private fun searchPlace(query: String) {
        if (query.isBlank()) return
        val seq = ++searchSeq
        setSearching(true)
        thread {
            val hit = geocodeSearch(query)
            runOnUiThread {
                if (isFinishing || isDestroyed || seq != searchSeq) return@runOnUiThread
                setSearching(false, seq)
                if (hit != null) {
                    flyTo(hit)
                    hideKeyboard()
                } else {
                    Toast.makeText(this, "Place not found", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setSearching(on: Boolean, seq: Int = searchSeq) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            searchProgress.visibility = if (on) View.VISIBLE else View.GONE
            return
        }
        searchProgress.animate().cancel()
        if (on) {
            searchProgress.alpha = 0f
            searchProgress.visibility = View.VISIBLE
            searchProgress.animate().alpha(1f).setDuration(150).start()
        } else {
            searchProgress.animate().alpha(0f).setDuration(150).withEndAction {
                if (seq == searchSeq) searchProgress.visibility = View.GONE
            }.start()
        }
    }

    private fun flyTo(p: GeoPoint) {
        userPicked = true
        val ctrl = map.controller
        val from = map.mapCenter
        val fromZoom = map.zoomLevel
        if (!ValueAnimator.areAnimatorsEnabled() || from == null) {
            ctrl.setZoom(17.0)
            ctrl.setCenter(p)
            setChosen(p)
            return
        }
        val seq = ++mapAnimSeq
        mapAnimator?.cancel()
        mapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                ctrl.setCenter(GeoPoint(from.latitude + (p.latitude - from.latitude) * t, from.longitude + (p.longitude - from.longitude) * t))
                ctrl.setZoom(fromZoom + (17.0 - fromZoom) * t)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { if (seq == mapAnimSeq) setChosen(p) }
            })
            start()
        }
    }

    private fun setAddressText(s: String) {
        if (addressLabel.text.toString() == s) return
        if (!ValueAnimator.areAnimatorsEnabled()) { addressLabel.text = s; return }
        addressLabel.animate().cancel()
        addressLabel.animate().alpha(0f).setDuration(100).withEndAction {
            addressLabel.text = s
            addressLabel.animate().alpha(1f).setDuration(150).start()
        }.start()
    }

    private fun hideKeyboard() {
        searchField.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchField.windowToken, 0)
    }

    private fun geocodeSearch(query: String): GeoPoint? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=" + java.net.URLEncoder.encode(query, "UTF-8"))
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "RelayAgent/1.0 (com.example.agent)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = org.json.JSONArray(body)
            if (arr.length() == 0) return null
            val o = arr.getJSONObject(0)
            GeoPoint(o.getString("lat").toDouble(), o.getString("lon").toDouble())
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun reverseGeocode(lat: Double, lng: Double): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(String.format(Locale.US,
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18&lat=%.6f&lon=%.6f", lat, lng))
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "RelayAgent/1.0 (com.example.agent)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val display = org.json.JSONObject(body).optString("display_name")
            if (display.isBlank()) null
            else display.split(",").take(3).joinToString(", ") { it.trim() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        runCatching { myLocation.enableMyLocation() }
    }

    override fun onPause() {
        super.onPause()
        runCatching { myLocation.disableMyLocation() }
        handler.removeCallbacksAndMessages(null)
        map.onPause()
    }

    override fun onDestroy() {
        map.onDetach()
        super.onDestroy()
    }
}
