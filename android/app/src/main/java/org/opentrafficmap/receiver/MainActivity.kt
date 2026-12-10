package org.opentrafficmap.receiver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.preference.PreferenceManager
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import org.opentrafficmap.receiver.databinding.ActivityMainBinding
import org.opentrafficmap.receiver.hud.android.HudHost
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style as MlStyle
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.util.LinkedList

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: FrameLogAdapter
    private val reader = FrameReader()
    private var usb: UsbSerialController? = null
    private var bt: BluetoothController? = null
    private val mqttBridges = mutableListOf<MqttBridge>()
    private lateinit var recorder: FrameRecorder
    private lateinit var locationManager: LocationManager
    private var mapLibreMap: MapLibreMap? = null
    private var currentStyleUrl: String? = null
    private var styleSerial = 0          // lets a late-arriving dark style notice that a newer choice superseded it
    private var locationTracking = false
    private lateinit var markers: MarkerLayer
    private lateinit var geiger: GeigerCounter
    private lateinit var hud: HudHost
    private val hudBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { if (::hud.isInitialized) hud.hide() }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val rateWindow = LinkedList<Long>()
    private var totalFrames = 0L
    @Volatile private var lastCycle: BluetoothController.CycleConfig? = null
    @Volatile private var lastSpeedMps: Float = 0f
    @Volatile private var followEnabled: Boolean = false
    @Volatile private var spatLightEnabled: Boolean = true
    private var logExpanded = true
    private var bottomInset = 0          // height of the navigation bar, which the log panel runs behind

    // Button default tints (restored on IDLE)
    private var defaultBtnTintUsb: ColorStateList? = null
    private var defaultBtnTintBt:  ColorStateList? = null

    // Own GPS track
    @Volatile private var ownTrackEnabled: Boolean = false

    // Compass / bearing-up mode
    @Volatile private var compassMode: Boolean = false

    // Frame log: buffer fills on the main thread, drains every LOG_REFRESH_MS
    private val pendingLogFrames = mutableListOf<Frame>()

    private data class SpatRsu(
        val lat: Double, val lon: Double,
        val phase: SpatTemParser.Phase, val lastSeenMs: Long
    )
    private val spatRsus = mutableMapOf<Long, SpatRsu>()
    private var lastLocation: Location? = null

    // ---------------------------------------------------------------- launchers

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { r -> if (r.values.all { it }) startBt()
             else Toast.makeText(this, "BT: permission denied", Toast.LENGTH_SHORT).show() }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { startReceiverService() }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) { centreOnMyLocation(); startLocationUpdates() }
        else toast(getString(R.string.loc_perm_denied))
    }

    private val locationListener = LocationListener { loc ->
        lastSpeedMps = if (loc.hasSpeed()) loc.speed else 0f
        lastLocation = loc
        mapLibreMap?.locationComponent?.takeIf { it.isLocationComponentActivated }?.forceLocationUpdate(loc)
        if (followEnabled) followLocation(loc)
        if (ownTrackEnabled && ::binding.isInitialized)
            markers.addOwnTrackPoint(loc.latitude, loc.longitude, OWN_TRACK_MAX)
        if (::binding.isInitialized) {
            adapter.userLocation = loc          // for distance column
            updateSpeedOverlay(loc)
        }
        if (compassMode && loc.hasBearing() && ::binding.isInitialized) rotateMapTo(loc.bearing)
        updateSpatLight(loc)
        if (::hud.isInitialized) hud.onLocation(loc)
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Prefs.legalAccepted(this)) { showLegalDialog(); return }
        spatLightEnabled = Prefs.spatLightEnabled(this)
        setupUi()
    }

    private fun showLegalDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.legal_title)
            .setMessage(R.string.legal_body)
            .setCancelable(false)
            .setPositiveButton(R.string.legal_accept) { _, _ -> Prefs.setLegalAccepted(this, true); setupUi() }
            .setNegativeButton(R.string.legal_quit) { _, _ -> finish() }
            .show()
    }

    private fun setupUi() {
        MapLibre.getInstance(applicationContext)
        OfflineManager.getInstance(applicationContext).setMaximumAmbientCacheSize(600L * 1024 * 1024, null)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupEdgeToEdge()
        recorder = FrameRecorder(this)
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        followEnabled   = Prefs.followEnabled(this)
        ownTrackEnabled = Prefs.ownTrackEnabled(this)
        compassMode     = Prefs.compassMode(this)
        markers = MarkerLayer(this)
        geiger  = GeigerCounter(this)
        if (Prefs.audioFeedback(this)) geiger.start()
        hud = HudHost(this, binding.hudView, object : HudHost.Callbacks {
            override fun onHudClosed() = onHudClosedUi()
            override fun onHudSettings() { startActivity(Intent(this@MainActivity, HudSettingsActivity::class.java)) }
            override fun onHudMapHint(hint: HudHost.MapHint?): Boolean = applyHudMapHint(hint)
        })
        onBackPressedDispatcher.addCallback(this, hudBackCallback)
        binding.fabHud.setOnClickListener { openHud(false) }
        binding.fabHud.setOnLongClickListener { openHud(true); true }

        setSupportActionBar(binding.toolbar)
        binding.toolbar.setOnMenuItemClickListener(::onMenuItemClick)

        binding.map.onCreate(null)
        binding.map.getMapAsync { map ->
            mapLibreMap = map
            map.cameraPosition = CameraPosition.Builder().target(LatLng(51.0, 10.0)).zoom(5.0).build()
            map.uiSettings.isAttributionEnabled = true
            map.uiSettings.isLogoEnabled = false
            map.addOnMapClickListener { ll -> onMapTapped(ll) }
            loadStartStyle()
        }

        adapter = FrameLogAdapter(this) { f -> FrameDetailSheet.show(this, f) }
        binding.log.layoutManager = LinearLayoutManager(this)
        binding.log.adapter = adapter

        // Cache default button tints before any programmatic change
        defaultBtnTintUsb = binding.btnConnect.backgroundTintList
        defaultBtnTintBt  = binding.btnConnectBt.backgroundTintList

        binding.btnConnect.setOnClickListener { toggleUsb() }
        binding.btnConnectBt.setOnClickListener { toggleBt() }
        binding.fabLocate.setOnClickListener { onLocateClick() }
        binding.fabLayers.setOnClickListener { showLayerPicker() }
        binding.fabCompass.setOnClickListener { toggleCompassMode() }
        binding.logCollapseBtn.setOnClickListener { toggleLogPanel() }

        // Reflect saved compass mode on FAB immediately
        applyCompassFabTint()

        applyKeepScreenOn()
        wireSettingsBus()
        if (Prefs.mqttEnabled(this) && Prefs.mqttBrokerList(this).isNotEmpty()) startMqtt()
        if (followEnabled || ownTrackEnabled || compassMode) ensureLocation()
        mainHandler.post(rateRefresh)
        mainHandler.post(logRefresh)
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    private fun onMenuItemClick(item: android.view.MenuItem): Boolean = when (item.itemId) {
        R.id.action_settings -> { startActivity(Intent(this, SettingsActivity::class.java)); true }
        else -> false
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        binding.map.onStart()
        binding.map.onResume()
        hud.reloadConfig()
        hud.resume()
        applyKeepScreenOn()
        if (followEnabled || ownTrackEnabled || compassMode || hud.visible) ensureLocation()
    }

    override fun onPause() {
        super.onPause()
        if (!::binding.isInitialized) return
        hud.pause()
        binding.map.onPause()
        binding.map.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::binding.isInitialized) binding.map.onLowMemory()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopService(Intent(this, ReceiverForegroundService::class.java))
        usb?.stop(); bt?.stop(); stopMqtt()
        if (::recorder.isInitialized) recorder.stop()
        if (::locationManager.isInitialized) stopLocationUpdates()
        if (::binding.isInitialized) binding.map.onDestroy()
        if (::geiger.isInitialized) geiger.stop()
        if (::hud.isInitialized) hud.destroy()
        SettingsBus.liveRecorder = null
        SettingsBus.liveBtController = null
        SettingsBus.onHudChanged = null
        SettingsBus.onHudDemo = null
        SettingsBus.onDarkMapChanged = null
        mainHandler.removeCallbacksAndMessages(null)
    }

    // ----------------------------------------------------------- Settings bus

    private fun wireSettingsBus() {
        SettingsBus.liveRecorder = recorder
        SettingsBus.onFollowChanged = SettingsBus.OnFollowChanged { on ->
            followEnabled = on
            invalidateOptionsMenu()
            if (on || ownTrackEnabled || compassMode) ensureLocation() else stopLocationUpdates()
        }
        SettingsBus.onMqttToggle = SettingsBus.OnMqttToggle { on ->
            stopMqtt(); if (on) startMqtt()
        }
        SettingsBus.onRecordingToggle = SettingsBus.OnRecordingToggle { toggleRecording() }
        SettingsBus.onMapDownload = SettingsBus.OnMapDownload { downloadVisibleMap() }
        SettingsBus.onAudioChanged = SettingsBus.OnAudioChanged { on ->
            if (on) geiger.start() else geiger.stop()
        }
        SettingsBus.onSpatLightChanged = SettingsBus.OnSpatLightChanged { on ->
            spatLightEnabled = on
            if (!on) binding.spatLight.visibility = View.GONE
            else lastLocation?.let { updateSpatLight(it) }
        }
        SettingsBus.onCycleApply = SettingsBus.OnCycleApply { c ->
            lastCycle = c; SettingsBus.liveCycleConfig = c
            val ok = bt?.writeConfig(c) ?: false
            toast(getString(if (ok) R.string.cycle_saved else R.string.cycle_not_connected))
        }
        SettingsBus.onKeepScreenOnChanged = SettingsBus.OnKeepScreenOnChanged { applyKeepScreenOn() }
        SettingsBus.onDarkModeChanged = SettingsBus.OnDarkModeChanged { on ->
            AppCompatDelegate.setDefaultNightMode(
                if (on) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            )
        }
        SettingsBus.onDarkMapChanged = SettingsBus.OnDarkMapChanged { currentStyleUrl?.let { applyStyle(it) } }
        SettingsBus.onOwnTrackChanged = SettingsBus.OnOwnTrackChanged { on ->
            ownTrackEnabled = on
            if (!on) {
                markers.clearOwnTrack()
            }
            if (on) ensureLocation()
        }
        SettingsBus.onResetAll = SettingsBus.OnResetAll { resetAll() }
        SettingsBus.onHudChanged = SettingsBus.OnHudChanged { if (::hud.isInitialized) hud.reloadConfig() }
        SettingsBus.onHudDemo = SettingsBus.OnHudDemo { mainHandler.post { openHud(true) } }
    }

    // ------------------------------------------ Cycling HUD

    private fun openHud(demo: Boolean) {
        if (!demo) {
            if (!hasLocationPermission()) toast(getString(R.string.hud_no_location_perm))
            ensureLocation()
        }
        hudBackCallback.isEnabled = true
        hud.show(demo)
    }

    private fun onHudClosedUi() {
        hudBackCallback.isEnabled = false
        applyKeepScreenOn()
        if (!(followEnabled || ownTrackEnabled || compassMode)) stopLocationUpdates()
    }

    // ------------------------------------------ Keep screen on

    private fun applyKeepScreenOn() {
        if (!::binding.isInitialized) return
        val hudWants = ::hud.isInitialized && hud.visible && hud.live.config.keepScreenOn
        if (Prefs.keepScreenOn(this) || hudWants) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ------------------------------------------ Reset

    private fun resetAll() {
        pendingLogFrames.clear()
        if (::markers.isInitialized) markers.clear()
        adapter.clear()
        totalFrames = 0
        rateWindow.clear()
        spatRsus.clear()
        binding.logStats.text    = getString(R.string.log_stats, 0, 0)
        binding.emptyLog.visibility  = View.VISIBLE
        binding.spatLight.visibility = View.GONE
    }

    // ------------------------------------------ Log panel collapse

    /**
     * Draws behind the system bars: the toolbar colour continues up under the status bar and the log panel runs down
     * behind the navigation bar. The window insets keep controls and text clear of both.
     */
    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.statusSpace.updateLayoutParams { height = bars.top }
            root.updatePadding(left = bars.left, right = bars.right)
            binding.log.updatePadding(bottom = bars.bottom)
            bottomInset = bars.bottom
            if (!logExpanded) applyLogSplit()
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    /** Where the map ends and the log header starts. Collapsed, the header sits just above the navigation bar. */
    private fun applyLogSplit() {
        val h = binding.root.height.toFloat()
        val header = binding.logHeader.height.takeIf { it > 0 } ?: (36 * resources.displayMetrics.density).toInt()
        val collapsed = if (h > 0f) (1f - (header + bottomInset) / h).coerceIn(0.5f, 0.99f) else 0.96f
        val cs = ConstraintSet()
        cs.clone(binding.root)
        cs.setGuidelinePercent(R.id.logSplit, if (logExpanded) 0.70f else collapsed)
        cs.applyTo(binding.root)
    }

    private fun toggleLogPanel() {
        logExpanded = !logExpanded
        applyLogSplit()
        binding.log.visibility = if (logExpanded) View.VISIBLE else View.GONE
        if (!logExpanded) binding.emptyLog.visibility = View.GONE
        else if (adapter.itemCount == 0) binding.emptyLog.visibility = View.VISIBLE
        binding.logCollapseBtn.rotation = if (logExpanded) 0f else 180f
    }

    // ------------------------------------------ Map layers

    private fun loadStartStyle() {
        val saved = Prefs.mapLayer(this)
        if (saved.startsWith("http") || saved.startsWith("asset://")) { applyStyle(saved); return }
        // First run (or legacy osmdroid key): pick a default from the server's style list.
        Thread {
            val pick = MapStyles.pickDefault(MapStyles.fetch())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Prefs.setMapLayer(this, pick.url); applyStyle(pick.url)
            }
        }.start()
    }

    /**
     * Shows the style at [url]. The map is drawn from the style document, which knows nothing of the app's
     * dark mode, so in a dark UI the document is fetched and recoloured ([DarkStyle]) before it is loaded.
     * Any failure (offline without a cached copy, an unreadable style) shows the original style instead.
     */
    private fun applyStyle(url: String) {
        val map = mapLibreMap ?: return
        currentStyleUrl = url
        val serial = ++styleSerial
        if (!Prefs.darkMap(this) || !isNightUi() || DarkStyle.looksDark(null, url)) {
            showStyle(map, MlStyle.Builder().fromUri(url))
            return
        }
        val app = applicationContext
        Thread {
            val dark = try { MapStyles.darkJson(app, url) } catch (_: Exception) { null }
            runOnUiThread {
                if (isDestroyed || serial != styleSerial) return@runOnUiThread
                showStyle(map, MlStyle.Builder().let { if (dark != null) it.fromJson(dark) else it.fromUri(url) })
            }
        }.start()
    }

    private fun showStyle(map: MapLibreMap, builder: MlStyle.Builder) {
        markers.detach()
        map.setStyle(builder) { style ->
            markers.attach(style)
            if (hasLocationPermission()) enableLocationPuck(style)
        }
    }

    private fun showLayerPicker() {
        Thread {
            val styles = MapStyles.fetch()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val styles = styles + MapStyles.BUILTIN
                val current = styles.indexOfFirst { it.url == currentStyleUrl }
                AlertDialog.Builder(this)
                    .setTitle(R.string.map_layer_title)
                    .setSingleChoiceItems(styles.map { it.name }.toTypedArray(), current) { dlg, which ->
                        Prefs.setMapLayer(this, styles[which].url)
                        applyStyle(styles[which].url)
                        dlg.dismiss()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.start()
    }

    private fun onMapTapped(ll: LatLng): Boolean {
        val map = mapLibreMap ?: return false
        val pt = map.projection.toScreenLocation(ll)
        val hit = map.queryRenderedFeatures(pt, MarkerLayer.LYR_CAMS, MarkerLayer.LYR_FRAMES)
            .firstNotNullOfOrNull { markers.describe(it) } ?: return false
        AlertDialog.Builder(this).setTitle(hit.first).setMessage(hit.second)
            .setPositiveButton(android.R.string.ok, null).show()
        return true
    }

    @Suppress("MissingPermission")
    private fun enableLocationPuck(style: MlStyle) {
        val lc = mapLibreMap?.locationComponent ?: return
        try {
            // We feed fixes ourselves from LocationManager (no Play Services engine).
            lc.activateLocationComponent(
                LocationComponentActivationOptions.builder(this, style)
                    .useDefaultLocationEngine(false).build())
            lc.isLocationComponentEnabled = true
            lc.renderMode = RenderMode.COMPASS
            lastLocation?.let { lc.forceLocationUpdate(it) }
        } catch (_: SecurityException) {}
    }

    // ------------------------------------------ Compass / bearing-up

    private fun toggleCompassMode() {
        compassMode = !compassMode
        Prefs.setCompassMode(this, compassMode)
        applyCompassFabTint()
        if (!compassMode) {
            rotateMapTo(0f)  // reset to North-up
        } else {
            ensureLocation()
        }
        toast(getString(if (compassMode) R.string.compass_bearing_up else R.string.compass_north_up))
    }

    private fun rotateMapTo(bearing: Float) {
        if (hudMapHint) return
        val map = mapLibreMap ?: return
        map.easeCamera(CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().bearing(bearing.toDouble()).build()), 900)
    }

    private fun applyCompassFabTint() {
        if (!::binding.isInitialized) return
        binding.fabCompass.backgroundTintList = if (compassMode)
            ColorStateList.valueOf(0xFF2196F3.toInt())   // blue = active
        else
            defaultBtnTintUsb  // same neutral tint as other FABs
    }

    // ------------------------------------------ Speed overlay

    private fun updateSpeedOverlay(loc: Location) {
        val unit = if (::hud.isInitialized) hud.live.config.unit else org.opentrafficmap.receiver.hud.SpeedUnit.KMH
        val bearingText = if (loc.hasBearing()) formatBearing(loc.bearing) else "—°"
        binding.speedOverlay.text = "$bearingText  ${"%3.0f %s".format(unit.fromMps(loc.speed.toDouble()), unit.label)}"
        binding.speedOverlay.visibility = View.VISIBLE
    }

    private fun formatBearing(deg: Float): String {
        val card = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val idx = ((deg / 45f + 0.5f).toInt() % 8).coerceIn(0, 7)
        return "%03.0f° %s".format(deg, card[idx])
    }

    // ------------------------------------------------------- Foreground service

    private fun ensureServiceRunning() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startReceiverService()
        }
    }

    private fun startReceiverService() {
        val intent = Intent(this, ReceiverForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    // -------------------------------------------------------------- USB

    private fun toggleUsb() {
        if (usb == null) {
            ensureServiceRunning()
            usb = UsbSerialController(this, ::onSerialBytes, ::onUsbState).also { it.start() }
        } else {
            usb?.stop(); usb = null
            onUsbState(UsbSerialController.State.IDLE, null)
        }
    }

    private fun onUsbState(state: UsbSerialController.State, info: String?) = runOnUiThread {
        binding.btnConnect.text = when (state) {
            UsbSerialController.State.IDLE       -> getString(R.string.connect)
            UsbSerialController.State.REQUESTING -> info ?: getString(R.string.usb_connecting)
            UsbSerialController.State.CONNECTED  -> "${getString(R.string.disconnect)} ${info ?: ""}"
            UsbSerialController.State.ERROR      -> "${getString(R.string.usb_error_btn)}  ${info?.take(22) ?: ""}"
        }
        binding.btnConnect.backgroundTintList = when (state) {
            UsbSerialController.State.IDLE       -> defaultBtnTintUsb
            UsbSerialController.State.REQUESTING -> ColorStateList.valueOf(0xFFFF9800.toInt())
            UsbSerialController.State.CONNECTED  -> ColorStateList.valueOf(0xFF4CAF50.toInt())
            UsbSerialController.State.ERROR      -> ColorStateList.valueOf(0xFFF44336.toInt())
        }
    }

    // --------------------------------------------------------------- BT

    private fun toggleBt() {
        if (bt == null) {
            val missing = BluetoothController.runtimePermissions().filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) { btPermissionLauncher.launch(missing.toTypedArray()); return }
            startBt()
        } else {
            bt?.stop(); bt = null
            SettingsBus.liveBtController = null
            onBtState(BluetoothController.State.IDLE, null)
        }
    }

    private fun startBt() {
        ensureServiceRunning()
        bt = BluetoothController(
            context  = this,
            onBytes  = ::onSerialBytes,
            onState  = ::onBtState,
            onConfig = { lastCycle = it; SettingsBus.liveCycleConfig = it },
        ).also { it.start(); SettingsBus.liveBtController = it }
    }

    private fun onBtState(state: BluetoothController.State, info: String?) = runOnUiThread {
        binding.btnConnectBt.text = when (state) {
            BluetoothController.State.IDLE       -> getString(R.string.connect_bt)
            BluetoothController.State.SCANNING   -> info ?: getString(R.string.bt_scanning_label)
            BluetoothController.State.CONNECTING -> info ?: getString(R.string.bt_connecting_label)
            BluetoothController.State.CONNECTED  -> "${getString(R.string.disconnect_bt)} ${info ?: ""}"
            BluetoothController.State.ERROR      -> "${getString(R.string.bt_error_btn)}  ${info?.take(22) ?: ""}"
        }
        binding.btnConnectBt.backgroundTintList = when (state) {
            BluetoothController.State.IDLE       -> defaultBtnTintBt
            BluetoothController.State.SCANNING,
            BluetoothController.State.CONNECTING -> ColorStateList.valueOf(0xFFFF9800.toInt())
            BluetoothController.State.CONNECTED  -> ColorStateList.valueOf(0xFF4CAF50.toInt())
            BluetoothController.State.ERROR      -> ColorStateList.valueOf(0xFFF44336.toInt())
        }
    }

    // ---------------------------------------------------------- Location

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun onLocateClick() {
        if (!hasLocationPermission()) {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION); return
        }
        centreOnMyLocation()
    }

    private fun ensureLocation() {
        if (!hasLocationPermission()) {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION); return
        }
        startLocationUpdates()
    }

    @Suppress("MissingPermission")
    private fun startLocationUpdates() {
        if (locationTracking) return
        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f, locationListener, mainLooper)
            locationTracking = true
            mapLibreMap?.getStyle { enableLocationPuck(it) }
        } catch (_: SecurityException) {} catch (_: IllegalArgumentException) {}
    }

    private fun stopLocationUpdates() {
        try { locationManager.removeUpdates(locationListener) } catch (_: Exception) {}
        locationTracking = false
    }

    @Suppress("MissingPermission")
    private fun centreOnMyLocation() {
        startLocationUpdates()
        val loc = lastLocation ?: try {
            locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) { null }
        if (loc != null) {
            mapLibreMap?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(loc.latitude, loc.longitude), 15.0))
        } else {
            toast(getString(R.string.loc_unknown))
        }
    }

    // ------------------------------------------ Map behind the HUD radar

    /** True while the HUD radar steers the map camera; the follow and compass modes keep their hands off then. */
    @Volatile private var hudMapHint = false
    private var hintSaved: CameraPosition? = null
    private var hintCompass = true
    private var hintZoomCorr = 0.0

    /**
     * The V2X page of the HUD shows the map faintly through its radar disc. For that the map is centred on the
     * rider's position at the disc's centre, turned to the heading the app believes and scaled so that the disc's
     * rim is as far away as the radar says. Returns whether the map is following; null releases it again.
     */
    private fun applyHudMapHint(h: HudHost.MapHint?): Boolean {
        val map = mapLibreMap ?: return false
        if (h == null) {
            if (hudMapHint) {
                hudMapHint = false
                map.uiSettings.isCompassEnabled = hintCompass
                hintSaved?.let { map.moveCamera(CameraUpdateFactory.newCameraPosition(it)) }
                hintSaved = null
            }
            return false
        }
        val mv = binding.map
        if (map.style == null || mv.width == 0 || mv.height == 0 || h.rangeM <= 0.0) return false
        if (!hudMapHint) {
            hintSaved = map.cameraPosition
            hintCompass = map.uiSettings.isCompassEnabled
            map.uiSettings.isCompassEnabled = false
            hintZoomCorr = 0.0
            hudMapHint = true
        }
        // the disc's centre in the map view's own pixels (the HUD covers the whole window, the map maybe not)
        val a = IntArray(2); val b = IntArray(2)
        h.hud.getLocationInWindow(a); mv.getLocationInWindow(b)
        val dx = (a[0] - b[0] + h.cx) - mv.width / 2.0
        val dy = (a[1] - b[1] + h.cy) - mv.height / 2.0

        // physical pixels per metre the rim needs; MapLibre zoom 0 is 512 dp across the world
        val ppm = h.radiusPx / h.rangeM
        val dens = resources.displayMetrics.density.toDouble()
        val here = LatLng(h.lat, h.lon)
        val north100 = LatLng(h.lat + 100.0 / 111_320.0, h.lon)
        fun place(zoom: Double, target: LatLng) = map.moveCamera(CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(target).zoom(zoom.coerceIn(1.0, 21.5)).bearing(h.bearingDeg).tilt(0.0).build()))
        val zoom0 = Math.log(ppm / dens * 78271.516964 * Math.cos(Math.toRadians(h.lat))) / Math.log(2.0) + hintZoomCorr
        place(zoom0, here)
        // measure the scale actually obtained and correct it, so the map's scale cannot disagree with the rings
        val p0 = map.projection.toScreenLocation(here); val p1 = map.projection.toScreenLocation(north100)
        val got = Math.hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble())
        var zoom = zoom0
        if (got > 1.0) {
            val err = Math.log(ppm * 100.0 / got) / Math.log(2.0)
            hintZoomCorr = (hintZoomCorr + err).coerceIn(-4.0, 4.0)
            if (Math.abs(err) > 0.03) { zoom = zoom0 + err; place(zoom, here) }
        }
        // put the rider where the disc is: aim the camera at the point that is now dx/dy away on the other side
        if (Math.abs(dx) > 0.5 || Math.abs(dy) > 0.5) {
            val q = map.projection.fromScreenLocation(android.graphics.PointF((mv.width / 2.0 - dx).toFloat(), (mv.height / 2.0 - dy).toFloat()))
            place(zoom, q)
        }
        return true
    }

    /** Pan only — zoom is never changed here. */
    private fun followLocation(loc: Location) {
        if (hudMapHint) return
        mapLibreMap?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(loc.latitude, loc.longitude)))
    }

    // -------------------------------------------------------- Recording

    private fun toggleRecording(): String = if (recorder.isRecording) {
        val stopped = recorder.stop()
        getString(R.string.rec_stopped, recorder.frameCount, stopped?.absolutePath ?: "?")
    } else {
        val f = recorder.start()
        if (f != null) getString(R.string.rec_started, f.absolutePath) else "recording start failed"
    }

    // ------------------------------------------------------- Map cache

    private fun downloadVisibleMap() {
        val map = mapLibreMap
        val url = currentStyleUrl
        if (map == null || url == null) { toast(getString(R.string.map_dl_unsupported)); return }
        val zoomMin = map.cameraPosition.zoom
        val def = OfflineTilePyramidRegionDefinition(
            url, map.projection.visibleRegion.latLngBounds,
            zoomMin.toInt().toDouble(), (zoomMin.toInt() + 2).toDouble().coerceAtMost(14.0),
            resources.displayMetrics.density)
        toast(getString(R.string.map_dl_started))
        OfflineManager.getInstance(applicationContext).createOfflineRegion(def,
            "v2x2map-${System.currentTimeMillis()}".toByteArray(),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (status.isComplete) {
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                runOnUiThread { toast(getString(R.string.map_dl_done)) }
                            } else if (status.completedResourceCount % 50L == 0L) {
                                runOnUiThread { toast(getString(R.string.map_dl_progress,
                                    status.completedResourceCount, status.requiredResourceCount)) }
                            }
                        }
                        override fun onError(error: OfflineRegionError) {
                            runOnUiThread { toast("Map dl error: ${error.message}") }
                        }
                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            runOnUiThread { toast("Map dl: tile limit $limit exceeded") }
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }
                override fun onError(error: String) {
                    runOnUiThread { toast("Map dl: $error") }
                }
            })
    }

    // ------------------------------------------------------------ MQTT

    private fun startMqtt() {
        stopMqtt()
        val nodeId = Prefs.nodeId(this).trim().ifEmpty { getString(R.string.default_node_id) }
        Prefs.mqttBrokerList(this).filter { it.isNotBlank() }.forEach { url ->
            MqttBridge(nodeId, normaliseBroker(url.trim())).also {
                it.start()
                mqttBridges.add(it)
            }
        }
    }

    private fun stopMqtt() {
        mqttBridges.forEach { it.stop() }
        mqttBridges.clear()
    }

    private fun normaliseBroker(s: String): String = when {
        s.startsWith("mqtts://") -> "ssl://" + s.removePrefix("mqtts://")
        s.startsWith("mqtt://")  -> "tcp://" + s.removePrefix("mqtt://")
        s.startsWith("ssl://")   -> s
        s.startsWith("tcp://")   -> s
        else                      -> "ssl://$s"
    }

    // ---------------------------------------------------------- Frames

    private fun onSerialBytes(chunk: ByteArray) {
        val frames = synchronized(reader) { reader.feed(chunk) }
        if (frames.isEmpty()) return
        runOnUiThread { handleFrames(frames) }
    }

    private fun handleFrames(frames: List<Frame>) {
        if (::hud.isInitialized) hud.onFrames(frames)
        val mqttFilter = Prefs.mqttFilterTypes(this)
        for (f in frames) {
            totalFrames++
            pendingLogFrames.add(f)          // buffered; drains in logRefresh
            markers.add(f)
            geiger.click(f.msgType)
            if (f.msgType.name in mqttFilter) mqttBridges.forEach { it.publish(f.payload) }
            if (recorder.isRecording) recorder.append(f)
            rateWindow.add(System.currentTimeMillis())

            if (f.msgType == ItsG5Decoder.MsgType.SPATEM && f.latLon != null) {
                val (lat, lon) = f.latLon
                spatRsus[f.stationId ?: 0L] = SpatRsu(lat, lon,
                    f.spatPhase ?: SpatTemParser.Phase.UNKNOWN, System.currentTimeMillis())
                lastLocation?.let { updateSpatLight(it) }
            }
        }
    }

    private fun updateSpatLight(loc: Location) {
        if (!spatLightEnabled) return
        val now = System.currentTimeMillis()
        spatRsus.entries.removeAll { now - it.value.lastSeenMs > 30_000 }
        if (spatRsus.isEmpty()) { binding.spatLight.visibility = View.GONE; return }

        val results = FloatArray(2)
        val nearest = spatRsus.values.filter { rsu ->
            Location.distanceBetween(loc.latitude, loc.longitude, rsu.lat, rsu.lon, results)
            val dist = results[0]
            if (dist > 400f) return@filter false
            if (loc.hasBearing()) {
                val diff = Math.abs(((loc.bearing - results[1] + 180f + 360f) % 360f) - 180f)
                diff < 70f
            } else dist < 250f
        }.minByOrNull { rsu ->
            Location.distanceBetween(loc.latitude, loc.longitude, rsu.lat, rsu.lon, results)
            results[0]
        }

        if (nearest == null) { binding.spatLight.visibility = View.GONE; return }
        binding.spatLight.visibility = View.VISIBLE
        applyPhaseColors(nearest.phase)
    }

    private fun applyPhaseColors(phase: SpatTemParser.Phase) {
        val DIM = 0x33
        fun tint(active: Boolean, r: Int, g: Int, b: Int): ColorStateList {
            val alpha = if (active) 0xFF else DIM
            return ColorStateList.valueOf((alpha shl 24) or (r shl 16) or (g shl 8) or b)
        }
        binding.lightRed.backgroundTintList    = tint(phase == SpatTemParser.Phase.RED,    0xCC, 0x22, 0x22)
        binding.lightYellow.backgroundTintList = tint(phase == SpatTemParser.Phase.YELLOW, 0xCC, 0xAA, 0x00)
        binding.lightGreen.backgroundTintList  = tint(phase == SpatTemParser.Phase.GREEN,  0x22, 0xCC, 0x22)
    }

    /** Drains frame buffer into the grouped adapter every 300 ms. */
    private val logRefresh = object : Runnable {
        override fun run() {
            if (pendingLogFrames.isNotEmpty()) {
                val batch = pendingLogFrames.toList()
                pendingLogFrames.clear()
                adapter.addFrames(batch)
                if (logExpanded && binding.emptyLog.visibility != View.GONE)
                    binding.emptyLog.visibility = View.GONE
            }
            mainHandler.postDelayed(this, LOG_REFRESH_MS)
        }
    }

    private val rateRefresh = object : Runnable {
        override fun run() {
            val cutoff = System.currentTimeMillis() - 60_000
            while (rateWindow.isNotEmpty() && rateWindow.first() < cutoff) rateWindow.removeFirst()
            val rate = rateWindow.size
            val suffix = when {
                rate > 300 -> " ⚡"
                rate > 60  -> ""
                else       -> ""
            }
            binding.logStats.text = getString(R.string.log_stats, totalFrames.toInt(), rate) + suffix
            if (::markers.isInitialized) markers.prune()
            ReceiverForegroundService.instance?.updateStats(totalFrames.toInt(), rate)
            mainHandler.postDelayed(this, 1_000)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    companion object {
        private const val OWN_TRACK_MAX  = 2000
        private const val LOG_REFRESH_MS = 300L  // log drain interval
    }
}
