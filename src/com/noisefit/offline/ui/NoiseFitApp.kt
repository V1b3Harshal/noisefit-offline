package com.noisefit.offline.ui

import android.bluetooth.BluetoothDevice
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noisefit.offline.BleManager
import com.noisefit.offline.Trends
import com.noisefit.offline.Wear
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min

/** Every user action the screens can fire. Kept in one bag so screens stay stateless. */
data class Actions(
    val connect: () -> Unit = {},
    val connectDevice: (BluetoothDevice) -> Unit = {},
    val disconnect: () -> Unit = {},
    val scan: () -> Unit = {},
    val stopScan: () -> Unit = {},
    val sync: () -> Unit = {},
    val findWatch: () -> Unit = {},
    val fetchInfo: () -> Unit = {},
    val bind: (String) -> Unit = {},
    val setAutoReconnect: (Boolean) -> Unit = {},
    val setAutoSync: (Boolean) -> Unit = {},
    val faces: () -> Unit = {},
    val setFace: (String) -> Unit = {},
    val toggleReminder: (String, Boolean) -> Unit = { _, _ -> },
    val setSleepHour: (Int) -> Unit = {},
    val setStepGoal: (Int) -> Unit = {},
    val setSleepGoalMin: (Int) -> Unit = {},
    val setStandGoal: (Int) -> Unit = {},
    val testReminder: (String) -> Unit = {},
    val setCustomReminder: (String, Int, Int, Int, Boolean) -> Unit = { _, _, _, _, _ -> },
    val clearCustomReminder: () -> Unit = {},
    val sendWeather: () -> Unit = {},
    val musicControl: (Int) -> Unit = {},
    val syncTime: () -> Unit = {},
    val clearWatchData: () -> Unit = {},
    val clearAppData: () -> Unit = {},
    val pushQuickReplies: () -> Unit = {},
    val resetQuickReplies: () -> Unit = {},
    val setQuickReplies: (List<String>) -> Unit = {},
    val showQuickReplies: () -> Unit = {},
    val setForwarding: (Boolean) -> Unit = {},
    val setNotificationPath: (Boolean) -> Unit = {},
    val setFilter: (String, Boolean) -> Unit = { _, _ -> },
    val testNotification: () -> Unit = {},
    val openConsole: () -> Unit = {},
    val notificationAccess: () -> Unit = {},
    val batteryOptimization: () -> Unit = {},
    val setDebugLogging: (Boolean) -> Unit = {},
    val clearLogs: () -> Unit = {},
)

private val CardShape = RoundedCornerShape(32.dp)
private val SoftShape = RoundedCornerShape(24.dp)
private val PillShape = RoundedCornerShape(50)

@Composable
fun NoiseFitApp(state: LinkState, actions: Actions) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val title = when (tab) {
        0 -> "Today"
        1 -> "Vitals"
        2 -> "Device"
        else -> "Settings"
    }

    Scaffold(
        containerColor = CmfBackground,
        topBar = { CmfHeader(title, state, actions) },
        bottomBar = {
            NavigationBar(containerColor = CmfSurfaceLowest, tonalElevation = 0.dp) {
                CmfNavItem(0, tab, "Today", Icons.Outlined.Home) { tab = it }
                CmfNavItem(1, tab, "Vitals", Icons.Outlined.FavoriteBorder) { tab = it }
                CmfNavItem(2, tab, "Device", Icons.Outlined.Info) { tab = it }
                CmfNavItem(3, tab, "Settings", Icons.Outlined.Settings) { tab = it }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> TodayScreen(state, actions)
                1 -> HealthScreen(state)
                2 -> DeviceScreen(state, actions)
                else -> SettingsScreen(state, actions)
            }
        }
    }
}

// ---------------- header / nav ----------------

@Composable
private fun CmfHeader(title: String, state: LinkState, actions: Actions) {
    Column(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "NoiseFit",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(8.dp))
            Pill("OFFLINE", CmfOnSurfaceVariant, CmfSurfaceContainer)
            Spacer(Modifier.weight(1f))
            ConnectionPill(state)
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(40.dp)
                    .background(RingOrange, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("NF", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(
                    LocalDate.now()
                        .format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.getDefault()))
                        .uppercase(Locale.getDefault()),
                    style = MaterialTheme.typography.labelSmall,
                    color = CmfOnSurfaceVariant,
                )
                Text(
                    title,
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            SyncPill(state, actions)
        }
    }
}

@Composable
private fun ConnectionPill(state: LinkState) {
    Row(
        Modifier
            .background(CmfSurfaceLowest, PillShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(statusColor(state.connection), 7.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            when (state.connection) {
                BleManager.STATE_READY -> "Connected"
                BleManager.STATE_CONNECTED -> "Linked"
                BleManager.STATE_CONNECTING -> "Connecting"
                else -> "Offline"
            } + if (state.vitals.battery >= 0) " · ${state.vitals.battery}%" else "",
            style = MaterialTheme.typography.labelMedium,
            color = CmfOnSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun SyncPill(state: LinkState, actions: Actions) {
    Row(
        Modifier
            .background(CmfSurfaceLowest, PillShape)
            .clickable {
                if (state.connection == BleManager.STATE_READY) actions.sync() else actions.connect()
            }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(if (state.connection == BleManager.STATE_READY) RingGreen else CmfOnSurfaceVariant, 7.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            if (state.connection == BleManager.STATE_READY) "Sync now" else "Connect",
            style = MaterialTheme.typography.labelMedium,
            color = CmfOnSurface,
        )
    }
}

@Composable
private fun Pill(text: String, content: Color, background: Color) {
    Box(
        Modifier
            .background(background, PillShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = content)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.CmfNavItem(
    index: Int,
    selected: Int,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onSelect: (Int) -> Unit,
) {
    NavigationBarItem(
        selected = selected == index,
        onClick = { onSelect(index) },
        icon = { Icon(icon, contentDescription = label) },
        label = { Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = RingOrange,
            selectedTextColor = RingOrange,
            indicatorColor = Color.Transparent,
            unselectedIconColor = CmfOnSurfaceVariant,
            unselectedTextColor = CmfOnSurfaceVariant,
        ),
    )
}

// ---------------- Today ----------------

@Composable
private fun TodayScreen(state: LinkState, actions: Actions) {
    val v = state.vitals
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { ActivityRingsCard(v, state.stepGoal, state.sleepGoalMin, state.standGoal) }
        item { VitalsGlance(state) }
        item { SecondaryVitals(v) }
        item { MusicCard(state, actions) }
        item { QuickActionsCard(actions) }
        item { InsightsCard(state.days) }
    }
}

@Composable
private fun ActivityRingsCard(v: Vitals, stepGoal: Int, sleepGoalMin: Int, standGoal: Int) {
    val rings = listOf(
        (v.steps.toFloat() / stepGoal).coerceIn(0f, 1f) to RingOrange,
        (v.standing.toFloat() / standGoal).coerceIn(0f, 1f) to RingGreen,
        (v.sleepMin.toFloat() / sleepGoalMin).coerceIn(0f, 1f) to RingPurple,
    )
    val completed = rings.map { it.first }.average()

    CmfCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(RingOrange, 9.dp)
            Spacer(Modifier.width(8.dp))
            Text("Activity Rings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Pill("GOAL 80%", CmfOnSurfaceVariant, CmfSurfaceContainer)
        }

        Spacer(Modifier.height(18.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(196.dp), contentAlignment = Alignment.Center) {
                ConcentricRings(rings, Modifier.fillMaxSize())
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "${(completed * 100).toInt()}%",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("COMPLETED", style = MaterialTheme.typography.labelSmall,
                        color = CmfOnSurfaceVariant)
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .background(CmfSurfaceContainer, RoundedCornerShape(20.dp))
                .padding(horizontal = 10.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RingTile("STEPS", if (v.steps >= 0) fmt(v.steps) else "—", "/ $stepGoal", RingOrange, Modifier.weight(1f))
            RingTile("SLEEP", Trends.duration(v.sleepMin), "/ ${Trends.duration(sleepGoalMin)}",
                RingGreen, Modifier.weight(1f))
            RingTile("STAND", if (v.standing >= 0) "${v.standing}" else "—", "/ $standGoal hrs",
                RingPurple, Modifier.weight(1f))
        }

        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(RingOrange, 7.dp)
            Spacer(Modifier.width(6.dp))
            Text("STEPS TODAY", style = MaterialTheme.typography.labelSmall,
                color = CmfOnSurfaceVariant, modifier = Modifier.weight(1f))
            Text(if (v.steps >= 0) "${(v.steps.toFloat() / stepGoal * 100).toInt().coerceIn(0, 100)}%" else "—",
                style = MaterialTheme.typography.labelLarge, color = CmfOnSurface)
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                if (v.steps >= 0) fmt(v.steps) else "—",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(4.dp))
            Text("/ ${fmt(stepGoal)}", style = MaterialTheme.typography.bodyMedium,
                color = CmfOnSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(
                if (v.day == LocalDate.now().toString()) "today" else v.day ?: "—",
                style = MaterialTheme.typography.labelMedium,
                color = CmfOnSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        ThinProgress((v.steps.toFloat() / stepGoal).coerceIn(0f, 1f), RingOrange)
    }
}

@Composable
private fun RingTile(
    label: String,
    value: String,
    goal: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(tint, 6.dp)
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(goal, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant)
    }
}

@Composable
private fun ConcentricRings(rings: List<Pair<Float, Color>>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = 11.dp.toPx()
        val gap = 16.dp.toPx()
        val maxR = (min(size.width, size.height) - stroke) / 2f
        rings.forEachIndexed { i, ring ->
            val r = maxR - i * gap
            val topLeft = Offset(center.x - r, center.y - r)
            val arcSize = Size(r * 2, r * 2)
            drawArc(
                color = CmfSurfaceHigh,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
            if (ring.first > 0.02f) {
                drawArc(
                    color = ring.second,
                    startAngle = -90f,
                    sweepAngle = 360f * ring.first,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
private fun VitalsGlance(state: LinkState) {
    val v = state.vitals
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Vitals Glance", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text(
                state.vitals.day?.let { "Synced $it" } ?: "Not synced",
                style = MaterialTheme.typography.labelMedium,
                color = RingOrange,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VitalCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                label = "HEART RATE",
                accent = CmfError,
                big = if (v.hrAvg >= 0) "${v.hrAvg}" else "—",
                unit = "BPM",
                caption = if (v.hrMin >= 0 && v.hrMax >= 0) "${v.hrMin} – ${v.hrMax} range" else "no range yet",
                spark = state.days.map { it.hrAvg },
                sparkColor = RingOrange,
            )
            VitalCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                label = "SLEEP",
                accent = SleepPurple,
                big = Trends.duration(v.sleepMin),
                unit = "/ ${Trends.duration(state.sleepGoalMin)}",
                caption = sleepVerdict(v.sleepScore),
                spark = state.days.map { it.sleepMin },
                sparkColor = SleepPurple,
                progress = (v.sleepMin.toFloat() / state.sleepGoalMin).coerceIn(0f, 1f),
            )
        }
    }
}

@Composable
private fun VitalCard(
    modifier: Modifier,
    label: String,
    accent: Color,
    big: String,
    unit: String,
    caption: String,
    spark: List<Int>,
    sparkColor: Color,
    progress: Float? = null,
) {
    Column(modifier.cmfCard(radius = 28.dp, elevation = 6.dp).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant,
                modifier = Modifier.weight(1f))
            Dot(accent, 8.dp)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(big, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Text(unit, style = MaterialTheme.typography.labelMedium, color = CmfOnSurfaceVariant)
        }
        Text(caption, style = MaterialTheme.typography.labelMedium, color = accent, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        if (progress != null) {
            ThinProgress(progress, sparkColor)
        } else {
            Sparkline(spark.filter { it >= 0 }.map { it.toFloat() }, sparkColor,
                Modifier.fillMaxWidth().height(34.dp))
        }
    }
}

@Composable
private fun SecondaryVitals(v: Vitals) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MiniVital("SpO₂", if (v.spo2 >= 0) "${v.spo2}" else "—", "relative", CmfSecondaryContainer,
            Modifier.weight(1f))
        MiniVital("Stress", if (v.stress >= 0) "${v.stress}" else "—", "relative", CmfTertiaryContainer,
            Modifier.weight(1f))
        MiniVital("HRV", if (v.hrvMs >= 0) "${v.hrvMs.toInt()}" else "—", "ms", CmfPrimaryContainer,
            Modifier.weight(1f))
    }
}

@Composable
private fun MiniVital(label: String, value: String, sub: String, tint: Color, modifier: Modifier) {
    Column(modifier.cmfCard(radius = 24.dp, elevation = 5.dp).padding(14.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            color = if (value == "—") CmfOnSurfaceVariant else tint)
        Text(sub, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant)
    }
}

@Composable
private fun QuickActionsCard(actions: Actions) {
    CmfCard {
        Text("Quick actions", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton("Sync health", actions.sync, Modifier.weight(1f))
            SoftButton("Ring watch", actions.findWatch, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton("Device info", actions.fetchInfo, Modifier.weight(1f))
            SoftButton("Watch dials", actions.faces, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        SoftButton("Push weather now", actions.sendWeather, Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text("Ring watch vibrates for ~15 s. This firmware has no speaker command for find-watch.",
            style = MaterialTheme.typography.bodySmall, color = CmfOnSurfaceVariant)
    }
}

@Composable
private fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = PillShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, CmfOutlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = CmfOnSurface),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MusicCard(state: LinkState, actions: Actions) {
    CmfCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(RingOrange, 9.dp)
            Spacer(Modifier.width(8.dp))
            Text("Music", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (state.musicAvailable && state.musicPlayer.isNotEmpty()) {
                Pill(state.musicPlayer.substringAfterLast('.').uppercase(Locale.US),
                    CmfOnSurfaceVariant, CmfSurfaceContainer)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            if (state.musicAvailable && state.musicTitle.isNotEmpty()) state.musicTitle
            else "Nothing playing on the phone",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (state.musicAvailable && state.musicArtist.isNotEmpty()) {
            Text(
                state.musicArtist,
                style = MaterialTheme.typography.bodyMedium,
                color = CmfOnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!state.notifyAccess) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Enable Notification Access so the app can read the phone's player.",
                style = MaterialTheme.typography.labelSmall,
                color = CmfOnSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton("Prev", { actions.musicControl(Wear.CTRL_PREV) }, Modifier.weight(1f))
            SoftButton(
                if (state.musicPlaying) "Pause" else "Play",
                { actions.musicControl(if (state.musicPlaying) Wear.CTRL_PAUSE else Wear.CTRL_PLAY) },
                Modifier.weight(1f),
            )
            SoftButton("Next", { actions.musicControl(Wear.CTRL_NEXT) }, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SoftButton("Vol −", { actions.musicControl(Wear.CTRL_VOLUME_DOWN) }, Modifier.weight(1f))
            Text(
                "${state.musicVolume} / ${state.musicMaxVolume}",
                style = MaterialTheme.typography.labelMedium,
                color = CmfOnSurfaceVariant,
                modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            SoftButton("Vol +", { actions.musicControl(Wear.CTRL_VOLUME_UP) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun InsightsCard(days: List<Trends.Day>) {
    CmfCard {
        Text("Insights", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(10.dp))
        val insights = Trends.insights(days)
        if (insights.isEmpty()) {
            Text("Sync a few days and insights appear here.",
                style = MaterialTheme.typography.bodyMedium, color = CmfOnSurfaceVariant)
        }
        insights.forEach { line ->
            Row(Modifier.padding(vertical = 4.dp)) {
                Dot(RingOrange, 6.dp, Modifier.padding(top = 7.dp))
                Spacer(Modifier.width(8.dp))
                Text(line, style = MaterialTheme.typography.bodyMedium, color = CmfOnSurface)
            }
        }
    }
}

// ---------------- Vitals ----------------

@Composable
private fun HealthScreen(state: LinkState) {
    var period by remember { mutableIntStateOf(7) }
    val v = state.vitals
    // "Today" is the live snapshot, not the newest stored row: after a morning sync that row can
    // still be yesterday's, which made a "Today" chart show the wrong day.
    val days = if (period == 1) listOf(todayDay(v, state.days.lastOrNull()))
               else state.days.takeLast(period)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PeriodChip("Today", period == 1) { period = 1 }
                PeriodChip("7 days", period == 7) { period = 7 }
                PeriodChip("30 days", period == 30) { period = 30 }
                Spacer(Modifier.weight(1f))
                Text(if (period == 1) "live" else "${days.size} stored",
                    style = MaterialTheme.typography.labelMedium,
                    color = CmfOnSurfaceVariant)
            }
        }
        item { ChartCard("Steps", days.map { it.steps }, RingOrange) { fmt(it.toInt()) } }
        item { ChartCard("Sleep", days.map { it.sleepMin }, SleepPurple) { Trends.duration(it.toInt()) } }
        item { ChartCard("Avg heart rate", days.map { it.hrAvg }, CmfError) { "${it.toInt()} bpm" } }
        item { ChartCard("SpO₂ (relative)", days.map { it.spo2 }, CmfTertiaryContainer) { it.toInt().toString() } }
        item { SleepSummaryCard(v, if (period == 1) state.days else days) }
        item { InsightsCard(days) }
    }
}

/** Current-day view built from the live snapshot, filled in with the last stored HR values. */
private fun todayDay(v: Vitals, fallback: Trends.Day?): Trends.Day = Trends.Day().apply {
    day = LocalDate.now().toString()
    steps = v.steps
    distance = v.distance
    calories = v.calories
    sleepMin = v.sleepMin
    sleepScore = v.sleepScore
    standing = v.standing
    spo2 = v.spo2
    stress = v.stress
    hrAvg = fallback?.hrAvg ?: -1
    hrMin = fallback?.hrMin ?: -1
    hrMax = fallback?.hrMax ?: -1
}

@Composable
private fun PeriodChip(text: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text, style = MaterialTheme.typography.labelLarge) },
        shape = PillShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = CmfSurfaceLowest,
            labelColor = CmfOnSurfaceVariant,
            selectedContainerColor = RingOrange,
            selectedLabelColor = Color.White,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = CmfOutlineVariant,
            selectedBorderColor = RingOrange,
        ),
    )
}

@Composable
private fun ChartCard(
    title: String,
    raw: List<Int>,
    tint: Color,
    format: (Float) -> String,
) {
    val values = raw.filter { it >= 0 }.map { it.toFloat() }
    val last = values.lastOrNull()
    val avg = if (values.isEmpty()) null else values.average().toFloat()

    CmfCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text(
                last?.let { format(it) } ?: "no data",
                style = MaterialTheme.typography.titleLarge,
                color = if (last == null) CmfOnSurfaceVariant else tint,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(12.dp))
        when {
            values.isEmpty() ->
                Text("No reading yet — sync the watch.", style = MaterialTheme.typography.bodySmall)
            values.size == 1 -> {
                Sparkline(values, tint, Modifier.fillMaxWidth().height(78.dp))
                Spacer(Modifier.height(8.dp))
                Text("today", style = MaterialTheme.typography.labelMedium,
                    color = CmfOnSurfaceVariant)
            }
            else -> {
                Sparkline(values, tint, Modifier.fillMaxWidth().height(78.dp))
                Spacer(Modifier.height(8.dp))
                Text("avg ${format(avg!!)} over ${values.size} day(s)",
                    style = MaterialTheme.typography.labelMedium, color = CmfOnSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Sparkline(values: List<Float>, tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (values.isEmpty()) return@Canvas
        val minV = values.min()
        val maxV = values.max()
        val range = (maxV - minV).takeIf { it > 0f } ?: 1f
        if (values.size == 1) {
            // A single day still deserves a mark: centre dot plus a faint baseline.
            val y = size.height / 2f
            drawLine(tint.copy(alpha = 0.25f), Offset(0f, y), Offset(size.width, y),
                strokeWidth = 1.5.dp.toPx())
            drawCircle(tint, radius = 5.dp.toPx(), center = Offset(size.width / 2f, y))
            return@Canvas
        }
        val stepX = size.width / (values.size - 1)
        val line = Path()
        values.forEachIndexed { i, value ->
            val x = i * stepX
            val y = size.height - ((value - minV) / range) * size.height
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(fill, tint.copy(alpha = 0.12f))
        drawPath(
            path = line,
            color = tint,
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun SleepSummaryCard(v: Vitals, averageDays: List<Trends.Day>) {
    val withSleep = averageDays.filter { it.sleepMin >= 0 }
    val avg = if (withSleep.isEmpty()) -1 else withSleep.sumOf { it.sleepMin } / withSleep.size

    CmfCard {
        Text("Sleep summary", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(10.dp))
        Row {
            StatBlock("Last night", Trends.duration(v.sleepMin), Modifier.weight(1f))
            StatBlock("Score", if (v.sleepScore >= 0) "${v.sleepScore}" else "—", Modifier.weight(1f))
            StatBlock("Average", Trends.duration(avg), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        val stages = listOf(
            Triple("Awake", v.sleepAwake, RingOrange),
            Triple("Light", v.sleepLight, CmfSecondaryContainer),
            Triple("Deep", v.sleepDeep, Color(0xFF3631B4)),
            Triple("REM", v.sleepRem, Color(0xFFC2C1FF)),
        ).filter { it.second > 0 }
        if (stages.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(PillShape),
            ) {
                stages.forEach { (_, pct, color) ->
                    Box(
                        Modifier
                            .weight(pct.toFloat())
                            .fillMaxHeight()
                            .background(color),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                stages.forEach { (label, pct, color) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(color, 7.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("$label $pct%", style = MaterialTheme.typography.labelMedium,
                            color = CmfOnSurfaceVariant)
                    }
                }
            }
        } else {
            Text(
                "Stage breakdown arrives with the next sleep sync.",
                style = MaterialTheme.typography.labelMedium,
                color = CmfOnSurfaceVariant,
            )
        }
    }
}

// ---------------- Device ----------------

@Composable
private fun DeviceScreen(state: LinkState, actions: Actions) {
    var key by rememberSaveable { mutableStateOf("") }
    var scanning by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.lastKey) { if (key.isBlank()) key = state.lastKey }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Link", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    Dot(statusColor(state.connection), 8.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(state.status, style = MaterialTheme.typography.labelMedium,
                        color = statusColor(state.connection), maxLines = 1)
                }
                Spacer(Modifier.height(12.dp))
                Row {
                    StatBlock("Battery", if (state.vitals.battery >= 0) "${state.vitals.battery}%" else "—",
                        Modifier.weight(1f))
                    StatBlock("Firmware", state.firmware ?: "—", Modifier.weight(1f))
                    StatBlock("Key", if (state.lastKey.isBlank()) "none" else "stored", Modifier.weight(1f))
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = actions.connect,
                        modifier = Modifier.weight(1f),
                        shape = PillShape,
                        colors = ButtonDefaults.buttonColors(containerColor = RingOrange),
                    ) { Text(if (state.connection == BleManager.STATE_READY) "Reconnect" else "Connect") }
                    OutlinedButton(
                        onClick = actions.disconnect,
                        modifier = Modifier.weight(1f),
                        shape = PillShape,
                        border = androidx.compose.foundation.BorderStroke(1.dp, CmfOutlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CmfOnSurface),
                    ) { Text("Disconnect") }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(
                        if (scanning) "Stop scan" else "Scan watches",
                        {
                            if (scanning) {
                                scanning = false
                                actions.stopScan()
                            } else {
                                scanning = true
                                actions.scan()
                            }
                        },
                        Modifier.weight(1f),
                    )
                    SoftButton("Ring watch", actions.findWatch, Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                SoftButton("Sync watch time", actions.syncTime, Modifier.fillMaxWidth())
            }
        }

        if (state.scans.isNotEmpty()) {
            item { SectionHeader("Nearby") }
            items(state.scans) { item ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .cmfCard(radius = 22.dp, elevation = 4.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(item.device.address, style = MaterialTheme.typography.labelMedium,
                            color = CmfOnSurfaceVariant)
                    }
                    Text("${item.rssi} dBm", style = MaterialTheme.typography.labelMedium,
                        color = CmfOnSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = {
                        scanning = false
                        actions.connectDevice(item.device)
                    }) { Text("Connect", color = RingOrange) }
                }
            }
        }

        item {
            CmfCard {
                Text("Pairing", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Enter random= from the watch's QR screen. It is remembered and replayed " +
                        "on every reconnect.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Pair key") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { actions.bind(key.trim()) },
                    enabled = key.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = RingOrange),
                ) { Text("APRICOT bind") }
            }
        }

        item {
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Watch dials", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f))
                    Text("${state.faces.size} stored", style = MaterialTheme.typography.labelMedium,
                        color = CmfOnSurfaceVariant)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Switching dials works; installing new ones is blocked by this firmware.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                if (state.faces.isEmpty()) {
                    Text("No dial list yet — connect and refresh.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CmfOnSurfaceVariant)
                } else {
                    state.faces.forEachIndexed { index, face ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Dial ${index + 1}",
                                    style = MaterialTheme.typography.titleMedium)
                                Text(face.id, style = MaterialTheme.typography.labelSmall,
                                    color = CmfOnSurfaceVariant, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            if (face.current) {
                                Pill("CURRENT", CmfTertiary, CmfSurfaceContainer)
                            } else {
                                TextButton(onClick = { actions.setFace(face.id) }) {
                                    Text("Set", color = RingOrange)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                SoftButton("Refresh dial list", actions.faces, Modifier.fillMaxWidth())
            }
        }

        item {
            CmfCard {
                Text("Reminders", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Built-ins repeat on the phone and arrive as notifications while the watch " +
                        "is connected. A custom reminder can work the same way, or be armed at " +
                        "a fixed time on the watch itself.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                state.reminders.forEach { reminder ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(reminder.label, style = MaterialTheme.typography.titleMedium)
                            Text(reminder.detail,
                                style = MaterialTheme.typography.labelMedium,
                                color = CmfOnSurfaceVariant)
                        }
                        TextButton(onClick = { actions.testReminder(reminder.id) }) {
                            Text("Test", color = RingOrange)
                        }
                        Switch(
                            checked = reminder.enabled,
                            onCheckedChange = { actions.toggleReminder(reminder.id, it) },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = RingOrange,
                                checkedThumbColor = Color.White,
                            ),
                        )
                    }
                }
                if (state.reminders.any { it.id == "sleep" && it.enabled }) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Bedtime hour", style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            actions.setSleepHour(((state.sleepHour + 23) % 24))
                        }) { Text("−", color = RingOrange) }
                        Text(hourLabel(state.sleepHour),
                            style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = {
                            actions.setSleepHour(((state.sleepHour + 1) % 24))
                        }) { Text("+", color = RingOrange) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = CmfSurfaceHigh)
                Spacer(Modifier.height(10.dp))
                Text("CUSTOM REMINDER", style = MaterialTheme.typography.labelSmall,
                    color = CmfOnSurfaceVariant)
                var customText by remember(state.customReminderText) {
                    mutableStateOf(state.customReminderText)
                }
                var customMinutes by remember(state.customReminderMinutes) {
                    mutableStateOf(state.customReminderMinutes.toString())
                }
                var fixedTime by remember(state.customReminderHour) {
                    mutableStateOf(state.customReminderHour >= 0)
                }
                var customHour by remember(state.customReminderHour) {
                    mutableStateOf(if (state.customReminderHour >= 0) state.customReminderHour else 22)
                }
                var customMinute by remember(state.customReminderMinute) {
                    mutableStateOf(state.customReminderMinute)
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it.take(50) },
                    placeholder = { Text("e.g. Take medication") },
                    singleLine = true,
                    shape = SoftShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { fixedTime = false }) {
                        Text(if (!fixedTime) "● Repeat" else "○ Repeat",
                            color = if (!fixedTime) RingOrange else CmfOnSurfaceVariant)
                    }
                    TextButton(onClick = { fixedTime = true }) {
                        Text(if (fixedTime) "● At a time" else "○ At a time",
                            color = if (fixedTime) RingOrange else CmfOnSurfaceVariant)
                    }
                }
                if (fixedTime) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Hour", style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { customHour = (customHour + 23) % 24 }) {
                            Text("−", color = RingOrange)
                        }
                        Text(hourLabel(customHour),
                            style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { customHour = (customHour + 1) % 24 }) {
                            Text("+", color = RingOrange)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Minute", style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { customMinute = (customMinute + 55) % 60 }) {
                            Text("−", color = RingOrange)
                        }
                        Text(String.format(Locale.US, "%02d", customMinute),
                            style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { customMinute = (customMinute + 5) % 60 }) {
                            Text("+", color = RingOrange)
                        }
                    }
                    Text("Fixed-time reminders live on the watch, so they fire even when the " +
                            "phone is away. The watch stores a limited number of them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CmfOnSurfaceVariant)
                } else {
                    OutlinedTextField(
                        value = customMinutes,
                        onValueChange = { customMinutes = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("Repeat every (minutes)") },
                        singleLine = true,
                        shape = SoftShape,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SoftButton("Save", {
                        val minutes = customMinutes.toIntOrNull() ?: 120
                        if (customText.isNotBlank()) {
                            actions.setCustomReminder(
                                customText,
                                minutes,
                                if (fixedTime) customHour else -1,
                                customMinute,
                                true,
                            )
                        }
                    })
                    if (state.customReminderText.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        SoftButton("Test", {
                            actions.testReminder("custom")
                        })
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = actions.clearCustomReminder) {
                            Text("Remove", color = CmfError)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = CmfSurfaceHigh)
                Spacer(Modifier.height(8.dp))
                Text("FROM THE PHONE", style = MaterialTheme.typography.labelSmall,
                    color = CmfOnSurfaceVariant)
                Text(
                    if (state.nextAlarm.isEmpty()) "No alarm in the clock app."
                    else "Next alarm ${state.nextAlarm} — also armed on the watch.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("Timers stay in the clock app; Android only exposes the next alarm.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CmfOnSurfaceVariant)
                if (state.weather.isNotEmpty()) {
                    Text("Weather ${state.weather} — pushed on connect and refresh.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (state.watchEvents.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("SCHEDULED ON WATCH", style = MaterialTheme.typography.labelSmall,
                        color = CmfOnSurfaceVariant)
                    state.watchEvents.forEach { event ->
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Dot(RingPurple, 6.dp, Modifier.padding(top = 6.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(event, style = MaterialTheme.typography.bodySmall,
                                color = CmfOnSurface)
                        }
                    }
                }
            }
        }
    }
}

// ---------------- Settings ----------------

@Composable
private fun SettingsScreen(state: LinkState, actions: Actions) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-reconnect", style = MaterialTheme.typography.titleMedium)
                        Text("Reconnect after an unexpected BLE drop",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = state.autoReconnect,
                        onCheckedChange = actions.setAutoReconnect,
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = RingOrange,
                            checkedThumbColor = Color.White,
                        ),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto health sync", style = MaterialTheme.typography.titleMedium)
                        Text("Pull the fitness archive every 15 minutes",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = state.autoSync,
                        onCheckedChange = actions.setAutoSync,
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = RingOrange,
                            checkedThumbColor = Color.White,
                        ),
                    )
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = CmfSurfaceHigh)
                Spacer(Modifier.height(12.dp))
                SoftButton("Open classic console (ADB hooks)", actions.openConsole,
                    Modifier.fillMaxWidth())
            }
        }

        item {
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Background", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f))
                    Dot(if (state.batteryUnrestricted) CmfTertiary else CmfError, 8.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.batteryUnrestricted) "Unrestricted" else "Optimized",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.batteryUnrestricted) CmfTertiary else CmfError)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "The link runs as a foreground service. Battery optimization can still " +
                        "suspend it on Doze or an aggressive OEM power saver.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                SoftButton(
                    if (state.batteryUnrestricted) "Battery settings"
                    else "Allow unrestricted background",
                    actions.batteryOptimization,
                    Modifier.fillMaxWidth(),
                )
            }
        }

        item {
            CmfCard {
                Text("Daily goals", style = MaterialTheme.typography.titleLarge)
                Text("Rings and progress bars use these targets.",
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                GoalField(
                    label = "Steps",
                    value = state.stepGoal.toString(),
                    suffix = "steps",
                ) { text -> text.toIntOrNull()?.let(actions.setStepGoal) }
                Spacer(Modifier.height(8.dp))
                GoalField(
                    label = "Sleep",
                    value = hoursText(state.sleepGoalMin),
                    suffix = "hours",
                    decimal = true,
                ) { text ->
                    text.toDoubleOrNull()?.let { actions.setSleepGoalMin(Math.round(it * 60).toInt()) }
                }
                Spacer(Modifier.height(8.dp))
                GoalField(
                    label = "Standing",
                    value = state.standGoal.toString(),
                    suffix = "hours",
                ) { text -> text.toIntOrNull()?.let(actions.setStandGoal) }
            }
        }

        item {
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Notifications", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f))
                    Dot(if (state.notifyAccess) CmfTertiary else CmfError, 8.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.notifyAccess) "Access on" else "No access",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.notifyAccess) CmfTertiary else CmfError)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "The watch mirrors phone notifications over BLE. Access is a system " +
                        "permission; forwarding and filters are ours.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                SoftButton(
                    if (state.notifyAccess) "Manage notification access" else "Grant notification access",
                    actions.notificationAccess,
                    Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                SoftButton("Send test notification", actions.testNotification,
                    Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Forward notifications", style = MaterialTheme.typography.titleMedium)
                        Text("Off keeps the watch quiet without revoking access",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = state.forwarding,
                        onCheckedChange = actions.setForwarding,
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = RingOrange,
                            checkedThumbColor = Color.White,
                        ),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("DELIVERY PATH", style = MaterialTheme.typography.labelSmall,
                    color = CmfOnSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PeriodChip("System (replies)", state.notifyPathSystem) {
                        actions.setNotificationPath(true)
                    }
                    PeriodChip("App", !state.notifyPathSystem) {
                        actions.setNotificationPath(false)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("SHOW ON WATCH", style = MaterialTheme.typography.labelSmall,
                    color = CmfOnSurfaceVariant)
                Text("Only the text is sent; the watch has no categories. Off = drop it on the phone.",
                    style = MaterialTheme.typography.bodySmall)
                FilterRow("Promotions", "Android marks it as marketing", state.allowPromotions) {
                    actions.setFilter("allowPromotions", it)
                }
                FilterRow("Social", "People, not shops", state.allowSocial) {
                    actions.setFilter("allowSocial", it)
                }
                FilterRow("Group summaries", "The “3 new messages” rollup", state.allowGroupSummary) {
                    actions.setFilter("allowGroupSummary", it)
                }
                FilterRow("Ongoing", "Navigation, uploads, progress bars", state.allowOngoing) {
                    actions.setFilter("allowOngoing", it)
                }
                FilterRow("Low priority", "Apps asking to stay quiet", state.allowLowPriority) {
                    actions.setFilter("allowLowPriority", it)
                }
            }
        }

        item {
            var newReply by remember { mutableStateOf("") }
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Quick replies", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = actions.showQuickReplies) {
                        Text("Refresh", color = RingOrange)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Canned replies offered when you answer a notification from the watch. " +
                        "Edit them here and they are pushed to the watch immediately.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                if (state.quickReplies.isEmpty()) {
                    Text("No replies set — add one below or reset to the defaults.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CmfOnSurfaceVariant)
                } else {
                    state.quickReplies.forEachIndexed { index, reply ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            QuickReplyField(
                                value = reply,
                                onCommit = { text ->
                                    actions.setQuickReplies(
                                        state.quickReplies.toMutableList()
                                            .also { it[index] = text }
                                    )
                                },
                                onRemove = {
                                    actions.setQuickReplies(
                                        state.quickReplies.filterIndexed { i, _ -> i != index }
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                actions.setQuickReplies(
                                    state.quickReplies.filterIndexed { i, _ -> i != index }
                                )
                            }) { Text("Remove", color = CmfError) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newReply,
                        onValueChange = { newReply = it.take(50) },
                        placeholder = { Text("New reply", color = CmfOnSurfaceVariant) },
                        singleLine = true,
                        shape = SoftShape,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    SoftButton("Add", {
                        val reply = newReply.trim()
                        if (reply.isNotEmpty()) {
                            actions.setQuickReplies(state.quickReplies + reply)
                            newReply = ""
                        }
                    })
                }
                Spacer(Modifier.height(10.dp))
                SoftButton("Reset to default replies", actions.resetQuickReplies,
                    Modifier.fillMaxWidth())
            }
        }

        item {
            var confirmErase by remember { mutableStateOf(false) }
            CmfCard {
                Text("Reset", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Clear what this app stored. A full watch factory reset stays in the " +
                        "watch's own Settings menu.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                SoftButton("Sync watch time", actions.syncTime, Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                SoftButton("Clear watch alarms + quick replies", actions.clearWatchData,
                    Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { confirmErase = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = PillShape,
                    border = androidx.compose.foundation.BorderStroke(1.dp, CmfError),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CmfError),
                ) { Text("Erase phone data", fontWeight = FontWeight.SemiBold) }

                if (confirmErase) {
                    AlertDialog(
                        onDismissRequest = { confirmErase = false },
                        title = { Text("Erase phone data?") },
                        text = {
                            Text(
                                "Deletes the pair key, health history, reminder settings, " +
                                    "daily goals and notification filters. The watch keeps " +
                                    "its binding, so re-enter its pair key to reconnect.",
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmErase = false
                                actions.clearAppData()
                            }) { Text("Erase", color = CmfError) }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmErase = false }) { Text("Cancel") }
                        },
                    )
                }
            }
        }

        item {
            CmfCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Debug logging", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Collects BLE and protocol details for troubleshooting. " +
                                "Off means nothing is logged.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = state.debugLogging,
                        onCheckedChange = actions.setDebugLogging,
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = RingOrange,
                            checkedThumbColor = Color.White,
                        ),
                    )
                }
            }
        }

        item { SectionHeader("Log") }
        item { LogCard(state, actions) }

        item {
            Text(
                "NoiseFit Offline 1.2.1 · APRICOT protocol · weather via Open-Meteo",
                style = MaterialTheme.typography.labelMedium,
                color = CmfOnSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LogCard(state: LinkState, actions: Actions) {
    val scroll = rememberScrollState()
    val lines = state.logs.takeLast(120)
    LaunchedEffect(lines.size) { scroll.animateScrollTo(scroll.maxValue) }

    CmfCard(padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (!state.debugLogging) "Debug logging is off"
                else "${state.logs.size} ${if (state.logs.size == 1) "line" else "lines"}",
                style = MaterialTheme.typography.labelMedium,
                color = CmfOnSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = actions.clearLogs) { Text("Clear", color = RingOrange) }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .verticalScroll(scroll),
        ) {
            lines.forEach { line ->
                Text(
                    line,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = when {
                        line.startsWith("[!]") -> CmfError
                        line.contains("ACK") || line.contains("SUCCESS") -> CmfTertiary
                        else -> CmfOnSurfaceVariant
                    },
                )
            }
        }
    }
}

// ---------------- shared bits ----------------

@Composable
private fun GoalField(
    label: String,
    value: String,
    suffix: String,
    decimal: Boolean = false,
    onCommit: (String) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value) }
    val focus = LocalFocusManager.current

    fun commit() {
        val clean = text.trim()
        if (clean.isNotEmpty() && clean != value) onCommit(clean)
    }

    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw.filter { it.isDigit() || (decimal && it == '.') }.take(6)
        },
        label = { Text(label) },
        suffix = { Text(suffix, color = CmfOnSurfaceVariant) },
        singleLine = true,
        shape = SoftShape,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = {
            commit()
            focus.clearFocus()
        }),
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { if (!it.isFocused) commit() },
    )
}

/** Whole hours when exact, otherwise up to two decimals ("8", "7.5"). */
private fun hoursText(minutes: Int): String =
    String.format(Locale.US, "%.2f", minutes / 60.0).trimEnd('0').trimEnd('.')

@Composable
private fun QuickReplyField(
    value: String,
    onCommit: (String) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember(value) { mutableStateOf(value) }
    val focus = LocalFocusManager.current

    fun commit() {
        val clean = text.trim()
        when {
            clean.isEmpty() -> onRemove()
            clean != value -> onCommit(clean)
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(50) },
        singleLine = true,
        shape = SoftShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            commit()
            focus.clearFocus()
        }),
        modifier = modifier.onFocusChanged { if (!it.isFocused) commit() },
    )
}

@Composable
private fun FilterRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = CmfOnSurface)
            Text(hint, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = RingOrange,
                checkedThumbColor = Color.White,
            ),
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun StatBlock(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = CmfOnSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ThinProgress(fraction: Float, tint: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(8.dp)
            .background(CmfSurfaceHigh, PillShape),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(8.dp)
                .background(tint, PillShape),
        )
    }
}

@Composable
private fun Dot(color: Color, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).background(color, CircleShape))
}

private fun statusColor(state: Int): Color = when (state) {
    BleManager.STATE_READY -> CmfTertiary
    BleManager.STATE_CONNECTED -> RingOrange
    BleManager.STATE_CONNECTING -> Color(0xFFB26A00)
    else -> CmfError
}

private fun sleepVerdict(score: Int): String = when {
    score < 0 -> "no score yet"
    score >= 80 -> "Good rest"
    score >= 60 -> "Fair rest"
    else -> "Short night"
}

private fun fmt(value: Int): String = String.format(Locale.US, "%,d", value)

private fun hourLabel(hour: Int): String =
    if (hour < 0) "off" else String.format(Locale.US, "%02d:00", hour)
