package com.noisefit.offline

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import com.noisefit.offline.ui.Actions
import com.noisefit.offline.ui.LinkState
import com.noisefit.offline.ui.NoiseFitApp
import com.noisefit.offline.ui.NoiseFitTheme
import com.noisefit.offline.ui.ScanItem
import kotlinx.coroutines.delay

/**
 * Compose shell for the companion app. It is a thin client of [WatchLinkService], exactly like
 * the classic [MainActivity]: the service owns the BLE link, this activity only renders state and
 * forwards user intents.
 */
class CompanionActivity : ComponentActivity(), WatchLinkService.UiListener {

    private val state = LinkState()
    private var service: WatchLinkService? = null
    private var bound = false
    private var permissionsRequested = false
    private val pending = ArrayList<(WatchLinkService) -> Unit>()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // The first launch used to try connecting before the Bluetooth dialog was answered, then
        // sit disconnected. Re-run the service's idle auto-connect once permissions settle.
        WatchLinkService.ensureStarted(this)
        maybeAskBatteryExemption()
    }

    private val actions = Actions(
        connect = { onLink { it.connectSaved() } },
        connectDevice = { device -> onLink { it.connect(device) } },
        disconnect = { onLink { it.disconnect() } },
        scan = { onLink { it.startScan() } },
        stopScan = { onLink { it.stopScan() } },
        sync = { onLink { it.fetchHealth() } },
        findWatch = { onLink { it.findWatch() } },
        fetchInfo = { onLink { it.fetchDeviceInfo(); it.fetchBattery() } },
        bind = { key -> onLink { it.apricotBind(key) } },
        setAutoReconnect = { enabled ->
            onLink { it.setAutoReconnect(enabled) }
            state.autoReconnect = enabled
        },
        setAutoSync = { enabled ->
            onLink { it.setAutoSync(enabled) }
            state.autoSync = enabled
        },
        faces = { onLink { it.fetchWatchFaceList() } },
        setFace = { id -> onLink { it.setWatchFace(id) } },
        toggleReminder = { id, enabled -> onLink { it.setReminderEnabled(id, enabled) } },
        setSleepHour = { hour -> onLink { it.setSleepTargetHour(hour) } },
        setStepGoal = { goal -> onLink { it.setStepGoal(goal) } },
        setSleepGoalMin = { minutes -> onLink { it.setSleepGoalMin(minutes) } },
        setStandGoal = { hours -> onLink { it.setStandGoal(hours) } },
        testReminder = { id -> onLink { it.testReminder(id) } },
        setCustomReminder = { text, minutes, atHour, atMinute, enabled ->
            onLink { it.setCustomReminder(text, minutes, atHour, atMinute, enabled) }
        },
        clearCustomReminder = { onLink { it.clearCustomReminder() } },
        sendWeather = { onLink { it.sendWeather() } },
        musicControl = { cmd -> onLink { it.musicControl(cmd) } },
        syncTime = { onLink { it.syncTime() } },
        clearWatchData = { onLink { it.clearWatchData() } },
        clearAppData = {
            onLink { it.clearAppData() }
            // The service stops itself; finish so the next launch binds a clean instance.
            finishAffinity()
        },
        pushQuickReplies = { onLink { it.pushQuickReplies() } },
        resetQuickReplies = { onLink { it.resetQuickReplies() } },
        setQuickReplies = { replies -> onLink { it.setQuickReplies(replies) } },
        showQuickReplies = { onLink { it.showQuickReplies() } },
        setForwarding = { enabled ->
            NotificationForwarder.setForwardingEnabled(this, enabled)
            state.forwarding = enabled
        },
        setNotificationPath = { systemPath ->
            onLink { it.setNotificationPath(systemPath) }
            state.notifyPathSystem = systemPath
        },
        setFilter = { key, value ->
            NotificationForwarder.setFilterFlag(this, key, value)
            state.refreshNotificationPrefs(this)
        },
        testNotification = {
            onLink { it.sendSystemNotification("test", "NoiseFit", "Test notification") }
        },
        openConsole = {
            startActivity(Intent(this, MainActivity::class.java))
        },
        notificationAccess = {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        },
        batteryOptimization = { requestBatteryExemption() },
        setDebugLogging = { enabled ->
            onLink { it.setDebugLogging(enabled) }
            state.debugLogging = enabled
            if (!enabled) state.logs.clear()
        },
        clearLogs = { state.logs.clear() },
    )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val link = (binder as WatchLinkService.LocalBinder).service()
            service = link
            bound = true
            state.bound = true
            link.addUiListener(this@CompanionActivity)
            link.logSnapshot().forEach { state.addLog(it) }
            // Seed the music panel: state is otherwise only refreshed by media callbacks, which do
            // not fire until something asks for the first read.
            link.pushCurrentMusic(true)
            state.refresh(link)
            // The service can already be READY when this activity binds (rebind/rotation), so the
            // READY callback has fired before we listened. Pull the device state ourselves.
            if (link.getConnectionState() == BleManager.STATE_READY) {
                link.fetchDeviceInfo()
                link.fetchBattery()
                link.fetchHealth()
            }
            flushPending()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service?.removeUiListener(this@CompanionActivity)
            service = null
            bound = false
            state.bound = false
            state.addLog("[!] Link service gone — rebinding on next resume")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        requestPermissionsIfNeeded()
        if (!permissionsRequested) maybeAskBatteryExemption()
        setContent {
            NoiseFitTheme {
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(1500)
                        state.refresh(service)
                        state.refreshNotificationPrefs(this@CompanionActivity)
                        state.notifyAccess = notificationAccessGranted()
                        state.batteryUnrestricted = ignoringBatteryOptimizations()
                    }
                }
                NoiseFitApp(state, actions)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Permission status is re-checked on every launch; the actual request happened in
        // onCreate. A clean install or a revoked grant must be caught before the link connects.
        state.notifyAccess = notificationAccessGranted()
        state.batteryUnrestricted = ignoringBatteryOptimizations()
        if (!permissionsRequested) maybeAskBatteryExemption()
        if (!bound) {
            WatchLinkService.ensureStarted(this)
            bindService(
                Intent(this, WatchLinkService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }
    }

    override fun onStop() {
        super.onStop()
        if (bound) {
            service?.removeUiListener(this)
            unbindService(connection)
            bound = false
            state.bound = false
        }
    }

    /** Queue link actions until the service binding lands, so a cold-start tap still works. */
    private fun onLink(block: (WatchLinkService) -> Unit) {
        WatchLinkService.ensureStarted(this)
        val link = service
        if (link == null) {
            pending.add(block)
            state.addLog("[*] Link service not bound yet — queued")
        } else {
            block(link)
            // Settings changes have no callback of their own; re-read so the UI shows them.
            state.refresh(link)
        }
    }

    private fun flushPending() {
        val link = service ?: return
        pending.forEach { it(link) }
        pending.clear()
    }

    // ---------------- WatchLinkService.UiListener ----------------

    override fun onServiceLog(line: String) {
        runOnUiThread { state.addLog(line) }
    }

    override fun onServiceState(stateCode: Int, message: String) {
        runOnUiThread {
            state.connection = stateCode
            state.status = message
            if (stateCode == BleManager.STATE_READY) {
                service?.let {
                    it.fetchDeviceInfo()
                    it.fetchBattery()
                    it.fetchHealth()
                    state.refresh(it)
                }
            } else if (stateCode == BleManager.STATE_DISCONNECTED) {
                state.deviceLabel = null
            }
        }
    }

    override fun onServiceDeviceFound(device: BluetoothDevice, rssi: Int, name: String?) {
        runOnUiThread {
            val item = ScanItem(device, name ?: device.address, rssi)
            val index = state.scans.indexOfFirst { it.device.address == device.address }
            if (index >= 0) state.scans[index] = item else state.scans.add(item)
        }
    }

    override fun onServiceWatchMessage(id: Int, payload: ByteArray) {
        runOnUiThread {
            if (id == 17) {
                state.identity = Wear.bindIdentity(payload)
                state.deviceLabel = state.identity
            }
            state.refresh(service)
        }
    }

    // ---------------- permissions ----------------

    private fun notificationAccessGranted(): Boolean =
        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this)
            .contains(packageName)

    private fun requestPermissionsIfNeeded() {
        val needed = ArrayList<String>()
        permissionsRequested = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addIfMissing(needed, Manifest.permission.BLUETOOTH_SCAN)
            addIfMissing(needed, Manifest.permission.BLUETOOTH_CONNECT)
            addIfMissing(needed, Manifest.permission.ACCESS_FINE_LOCATION)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            addIfMissing(needed, Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addIfMissing(needed, Manifest.permission.POST_NOTIFICATIONS)
        }
        addIfMissing(needed, Manifest.permission.ANSWER_PHONE_CALLS)
        if (needed.isNotEmpty()) {
            permissionsRequested = true
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun addIfMissing(out: MutableList<String>, permission: String) {
        if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
            out.add(permission)
        }
    }

    // ---------------- background survival ----------------

    private fun ignoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    /** Ask once per install; the Settings card keeps the toggle reachable afterwards. */
    private fun maybeAskBatteryExemption() {
        if (ignoringBatteryOptimizations()) return
        val prefs = getSharedPreferences("noisefit_offline", MODE_PRIVATE)
        if (prefs.getBoolean("battery_prompted", false)) return
        prefs.edit().putBoolean("battery_prompted", true).apply()
        requestBatteryExemption()
    }

    private fun requestBatteryExemption() {
        if (ignoringBatteryOptimizations()) return
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (ignored: Exception) {
                // OEM removed both screens; the foreground service still works as far as allowed.
            }
        }
    }
}
