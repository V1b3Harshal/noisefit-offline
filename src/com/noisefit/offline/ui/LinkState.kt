package com.noisefit.offline.ui

import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.noisefit.offline.BleManager
import com.noisefit.offline.HealthSnapshot
import com.noisefit.offline.NotificationForwarder
import com.noisefit.offline.ReminderEngine
import com.noisefit.offline.Trends
import com.noisefit.offline.WatchLinkService
import java.util.Locale

/** Immutable view of the watch's latest numbers, safe to read from Compose. */
data class Vitals(
    val steps: Int = -1,
    val distance: Int = -1,
    val calories: Int = -1,
    val sleepMin: Int = -1,
    val sleepScore: Int = -1,
    val sleepAwake: Int = -1,
    val sleepLight: Int = -1,
    val sleepDeep: Int = -1,
    val sleepRem: Int = -1,
    val hrAvg: Int = -1,
    val hrMin: Int = -1,
    val hrMax: Int = -1,
    val spo2: Int = -1,
    val stress: Int = -1,
    val standing: Int = -1,
    val hrvMs: Double = -1.0,
    val hrvBeats: Int = 0,
    val battery: Int = -1,
    val day: String? = null,
)

data class ScanItem(
    val device: BluetoothDevice,
    val name: String,
    val rssi: Int,
)

data class Face(val id: String, val current: Boolean)

data class Reminder(
    val id: String,
    val label: String,
    val enabled: Boolean,
    val detail: String = "",
    val fromWatch: Boolean = false,
)

/**
 * UI-side snapshot of {@link WatchLinkService}. Writes happen on the main thread; Compose
 * recomposes from the state objects directly, so no Flow/ViewModel layer is needed yet.
 */
class LinkState {
    var connection by mutableStateOf(BleManager.STATE_DISCONNECTED)
    var status by mutableStateOf("Disconnected")
    var deviceLabel by mutableStateOf<String?>(null)
    var identity by mutableStateOf<String?>(null)
    var firmware by mutableStateOf<String?>(null)
    var autoReconnect by mutableStateOf(false)
    var autoSync by mutableStateOf(true)
    var lastKey by mutableStateOf("")
    var bound by mutableStateOf(false)
    var vitals by mutableStateOf(Vitals())
    var days by mutableStateOf<List<Trends.Day>>(emptyList())

    var faces by mutableStateOf<List<Face>>(emptyList())
    var quickReplies by mutableStateOf<List<String>>(emptyList())
    var watchEvents by mutableStateOf<List<String>>(emptyList())
    var reminders by mutableStateOf<List<Reminder>>(emptyList())
    var sleepHour by mutableStateOf(23)
    var stepGoal by mutableStateOf(6000)
    var sleepGoalMin by mutableStateOf(480)
    var standGoal by mutableStateOf(12)
    var debugLogging by mutableStateOf(false)
    /** "Wed 07:30" from AlarmManager, empty when the clock app has no pending alarm. */
    var nextAlarm by mutableStateOf("")
    var weather by mutableStateOf("")
    var customReminderText by mutableStateOf("")
    var customReminderMinutes by mutableStateOf(120)
    var customReminderHour by mutableStateOf(-1)
    var customReminderMinute by mutableStateOf(0)
    var customReminderEnabled by mutableStateOf(false)

    var musicTitle by mutableStateOf("")
    var musicArtist by mutableStateOf("")
    var musicPlayer by mutableStateOf("")
    var musicPlaying by mutableStateOf(false)
    var musicAvailable by mutableStateOf(false)
    var musicVolume by mutableStateOf(0)
    var musicMaxVolume by mutableStateOf(0)

    var notifyAccess by mutableStateOf(false)
    /** True when Android will let the foreground BLE service run without battery trimming. */
    var batteryUnrestricted by mutableStateOf(false)
    var forwarding by mutableStateOf(true)
    var notifyPathSystem by mutableStateOf(true)
    var allowPromotions by mutableStateOf(false)
    var allowSocial by mutableStateOf(true)
    var allowOngoing by mutableStateOf(false)
    var allowGroupSummary by mutableStateOf(false)
    var allowLowPriority by mutableStateOf(false)

    val logs = mutableStateListOf<String>()
    val scans = mutableStateListOf<ScanItem>()

    fun addLog(line: String) {
        if (logs.size >= 400) logs.removeAt(0)
        logs.add(line)
    }

    /** Pull the service's current values. Cheap enough to run on a short timer. */
    fun refresh(service: WatchLinkService?) {
        if (service == null) return
        val snapshot: HealthSnapshot = service.healthSnapshot()
        val day = service.history().recentDays(1).lastOrNull()
        vitals = Vitals(
            steps = pick(snapshot.stepsToday, day?.steps),
            distance = pick(snapshot.distanceToday, day?.distance),
            calories = pick(snapshot.calorieToday, day?.calories),
            sleepMin = pick(snapshot.sleepDurationMin, day?.sleepMin),
            sleepScore = pick(snapshot.sleepScore, day?.sleepScore),
            sleepAwake = stagePct(snapshot.sleepAwakePct, snapshot.sleepAwakeMin, snapshot.sleepDurationMin),
            sleepLight = stagePct(snapshot.sleepLightPct, snapshot.sleepLightMin, snapshot.sleepDurationMin),
            sleepDeep = stagePct(snapshot.sleepDeepPct, snapshot.sleepDeepMin, snapshot.sleepDurationMin),
            sleepRem = stagePct(snapshot.sleepRemPct, snapshot.sleepRemMin, snapshot.sleepDurationMin),
            hrAvg = day?.hrAvg ?: -1,
            hrMin = day?.hrMin ?: -1,
            hrMax = day?.hrMax ?: -1,
            spo2 = pick(snapshot.lastSpo2, day?.spo2),
            stress = pick(snapshot.lastStress, day?.stress),
            standing = pick(snapshot.standingTotal, day?.standing),
            hrvMs = if (snapshot.hrvRmssd >= 0) snapshot.hrvRmssd
                    else (day?.hrvRmssdX10?.takeIf { it >= 0 }?.div(10.0) ?: -1.0),
            hrvBeats = if (snapshot.hrvBeats > 0) snapshot.hrvBeats else day?.hrvBeats ?: 0,
            battery = snapshot.batteryPct,
            day = snapshot.day ?: day?.day,
        )
        days = service.history().recentDays(30)
        firmware = service.firmwareVersion() ?: firmware
        autoReconnect = service.isAutoReconnect()
        autoSync = service.isAutoSync()
        lastKey = service.getLastKey() ?: ""
        faces = service.watchFaces().map { Face(it.id, it.current) }
        quickReplies = service.quickReplies()
        watchEvents = service.watchEvents()
        reminders = service.reminderRules().map {
            Reminder(it.id, reminderLabel(it), it.enabled, reminderDetail(it),
                it.kind == ReminderEngine.Kind.CUSTOM && it.scheduledHour >= 0)
        }
        sleepHour = service.getSleepTargetHour()
        stepGoal = service.stepGoal
        sleepGoalMin = service.sleepGoalMin
        standGoal = service.standGoal
        debugLogging = service.isDebugLogging
        nextAlarm = service.nextPhoneAlarmLabel()
        weather = service.weatherSummary()
        val custom = service.reminderRules().firstOrNull { it.id == "custom" }
        customReminderText = custom?.message ?: ""
        customReminderMinutes = custom?.intervalMinutes ?: 120
        customReminderHour = custom?.scheduledHour ?: -1
        customReminderMinute = custom?.scheduledMinute ?: 0
        customReminderEnabled = custom?.enabled ?: false
        notifyPathSystem = WatchLinkService.useSystemNotificationPath()
        musicTitle = service.musicTitle()
        musicArtist = service.musicArtist()
        musicPlayer = service.musicPlayer()
        musicPlaying = service.musicPlaying()
        musicAvailable = service.musicAvailable()
        musicVolume = service.musicVolume()
        musicMaxVolume = service.musicMaxVolume()
    }

    /** Notification-forwarding preferences live in shared prefs, not the service. */
    fun refreshNotificationPrefs(context: Context) {
        forwarding = NotificationForwarder.isForwardingEnabled(context)
        allowPromotions = NotificationForwarder.filterFlag(context, "allowPromotions", false)
        allowSocial = NotificationForwarder.filterFlag(context, "allowSocial", true)
        allowOngoing = NotificationForwarder.filterFlag(context, "allowOngoing", false)
        allowGroupSummary = NotificationForwarder.filterFlag(context, "allowGroupSummary", false)
        allowLowPriority = NotificationForwarder.filterFlag(context, "allowLowPriority", false)
    }

    private fun reminderLabel(r: ReminderEngine.Reminder): String = when (r.kind) {
        ReminderEngine.Kind.MOVE -> "Move"
        ReminderEngine.Kind.WATER -> "Drink water"
        ReminderEngine.Kind.STAND -> "Stand up"
        ReminderEngine.Kind.SLEEP -> "Bedtime"
        ReminderEngine.Kind.CUSTOM -> r.message ?: "Custom"
        else -> r.id
    }

    /** One-line "when" under a reminder, so the rules are readable without guesswork. */
    private fun reminderDetail(r: ReminderEngine.Reminder): String = when {
        r.kind == ReminderEngine.Kind.CUSTOM && r.scheduledHour >= 0 ->
            String.format(Locale.US, "At %02d:%02d · fires on the watch",
                r.scheduledHour, r.scheduledMinute)
        r.kind == ReminderEngine.Kind.CUSTOM ->
            "Every ${r.intervalMinutes} min · phone notification"
        r.kind == ReminderEngine.Kind.SLEEP -> "Fires at the bedtime hour below · also on the watch"
        r.intervalMinutes == 60 -> "Every hour · phone notification"
        r.intervalMinutes > 0 -> "Every ${r.intervalMinutes} min · phone notification"
        else -> ""
    }

    private fun pick(live: Int, stored: Int?): Int = if (live >= 0) live else stored ?: -1

    /** Percent from the watch when present, else derived from stage minutes. */
    private fun stagePct(pct: Int, minutes: Int, total: Int): Int = when {
        pct >= 0 -> pct
        minutes >= 0 && total > 0 -> Math.round(minutes * 100f / total)
        else -> -1
    }
}
