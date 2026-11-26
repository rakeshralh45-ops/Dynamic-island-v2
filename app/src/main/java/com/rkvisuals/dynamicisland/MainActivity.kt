package com.rkvisuals.dynamicisland

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

private val ColorBg = Color.Black
private val ColorCard = Color(0xFF1C1C1E)
private val ColorGreen = Color(0xFF30D158)
private val ColorOrange = Color(0xFFFF9F0A)
private val ColorMuted = Color(0xFF8E8E93)
private val ColorBlue = Color(0xFF0A84FF)

class MainActivity : ComponentActivity() {

    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogger.install(this)
        IslandPreferences.init(this)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = ColorBlue,
                    background = ColorBg,
                    surface = ColorCard,
                    onSurface = Color.White,
                    onBackground = Color.White
                )
            ) {
                SettingsScreen(resumeTick = resumeTick.intValue)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        OverlayControl.setCalibrating(true)
        resumeTick.intValue = resumeTick.intValue + 1
    }

    override fun onPause() {
        OverlayControl.setCalibrating(false)
        super.onPause()
    }
}

// ---------------------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------------------

private fun hasPostNotifications(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isIgnoringBattery(context: Context): Boolean {
    return try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    } catch (_: Throwable) {
        false
    }
}

private fun safeStart(context: Context, intent: Intent, label: String) {
    try {
        context.startActivity(intent)
    } catch (t: Throwable) {
        CrashLogger.record(context, label, t)
        Toast.makeText(context, "Could not open that settings screen", Toast.LENGTH_SHORT).show()
    }
}

private fun openOverlaySettings(context: Context) {
    safeStart(
        context,
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.packageName)
        ),
        "Open overlay settings"
    )
}

private fun openNotificationAccessSettings(context: Context) {
    safeStart(
        context,
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
        "Open notification access settings"
    )
}

private fun openBatterySettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    } catch (_: Throwable) {
        safeStart(context, Intent(Settings.ACTION_SETTINGS), "Open battery settings")
    }
}

private fun copyCrashLog(context: Context) {
    val text = CrashLogger.getLastReport(context)
    if (text.isBlank()) {
        Toast.makeText(context, "No crash log recorded yet", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Dynamic Island crash log", text))
        Toast.makeText(context, "Crash log copied. Paste it to Claude.", Toast.LENGTH_LONG).show()
    } catch (t: Throwable) {
        Toast.makeText(context, "Could not copy: " + t.message, Toast.LENGTH_LONG).show()
    }
}

// ---------------------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------------------

@Composable
private fun SettingsScreen(resumeTick: Int) {
    val context = LocalContext.current

    val settings by IslandPreferences.settings.collectAsState()
    val running by DynamicIslandService.running.collectAsState()
    val listenerConnected by IslandState.listenerConnected.collectAsState()

    var logTick by remember { mutableIntStateOf(0) }

    val overlayOk = remember(resumeTick) { Settings.canDrawOverlays(context) }
    val listenerOk = remember(resumeTick) {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
    val batteryOk = remember(resumeTick) { isIgnoringBattery(context) }
    var postNotifOk by remember(resumeTick) { mutableStateOf(hasPostNotifications(context)) }

    val postNotifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> postNotifOk = granted }

    // Starts or stops the overlay service whenever the master switch or permission changes.
    LaunchedEffect(settings.masterEnabled, overlayOk, resumeTick) {
        if (settings.masterEnabled && overlayOk) {
            if (!DynamicIslandService.running.value) DynamicIslandService.start(context)
        } else {
            DynamicIslandService.stop(context)
        }
    }

    val hasLog = remember(logTick, resumeTick) { CrashLogger.hasReport(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ColorBg)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            text = "Dynamic Island",
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Version 1.0",
            color = ColorMuted,
            fontSize = 13.sp
        )

        // ---- Status --------------------------------------------------------------------
        Spacer(Modifier.height(16.dp))
        SectionTitle("Status")
        CardBox {
            StatusRow(
                label = "Island overlay",
                value = if (running) "Running" else "Stopped",
                good = running
            )
            Spacer(Modifier.height(8.dp))
            StatusRow(
                label = "Notification listener",
                value = if (listenerConnected) "Connected" else "Not connected",
                good = listenerConnected
            )
        }

        // ---- Permissions ---------------------------------------------------------------
        Spacer(Modifier.height(20.dp))
        SectionTitle("Permissions")

        PermissionCard(
            title = "Display over other apps",
            description = "Required. Lets the island float over your screen.",
            granted = overlayOk,
            actionLabel = "Grant overlay permission",
            tag = "Required",
            onAction = { openOverlaySettings(context) }
        )
        Spacer(Modifier.height(10.dp))

        val listenerHint = if (Build.VERSION.SDK_INT >= 33) {
            "Required for notifications and music. If the switch is greyed out: Phone Settings, Apps, " +
                "Dynamic Island, menu (top right), Allow restricted settings. Then come back here."
        } else {
            "Required for notifications and music."
        }
        PermissionCard(
            title = "Notification access",
            description = listenerHint,
            granted = listenerOk,
            actionLabel = "Open notification access",
            tag = "Required",
            onAction = { openNotificationAccessSettings(context) }
        )
        Spacer(Modifier.height(10.dp))

        PermissionCard(
            title = "Battery optimization",
            description = "Recommended. Set this app to Unrestricted or Don't optimize so Android " +
                "does not stop the island in the background.",
            granted = batteryOk,
            actionLabel = "Open battery settings",
            tag = "Recommended",
            onAction = { openBatterySettings(context) }
        )

        if (Build.VERSION.SDK_INT >= 33) {
            Spacer(Modifier.height(10.dp))
            PermissionCard(
                title = "Show running notification",
                description = "Optional. Lets Android show the small \"Dynamic Island is running\" " +
                    "notification. The island works without it.",
                granted = postNotifOk,
                actionLabel = "Allow notification",
                tag = "Optional",
                onAction = { postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )
        }

        // ---- Features ------------------------------------------------------------------
        Spacer(Modifier.height(20.dp))
        SectionTitle("Features")
        CardBox {
            ToggleRow(
                title = "Dynamic Island",
                subtitle = "Master switch. Turns everything on or off.",
                checked = settings.masterEnabled,
                onChange = { v -> IslandPreferences.update { it.copy(masterEnabled = v) } }
            )
            ToggleRow(
                title = "Auto-hide when idle",
                subtitle = "Hide the pill when nothing is happening. It stays visible while this screen is open.",
                checked = settings.autoHideWhenIdle,
                onChange = { v -> IslandPreferences.update { it.copy(autoHideWhenIdle = v) } }
            )
            ToggleRow(
                title = "Notifications",
                subtitle = "Show incoming notifications in the island.",
                checked = settings.notificationsEnabled,
                onChange = { v -> IslandPreferences.update { it.copy(notificationsEnabled = v) } }
            )
            ToggleRow(
                title = "Media player",
                subtitle = "Show playing music with album art and controls.",
                checked = settings.mediaEnabled,
                onChange = { v -> IslandPreferences.update { it.copy(mediaEnabled = v) } }
            )
            ToggleRow(
                title = "Charging pill",
                subtitle = "Show battery percent for 4 seconds when you plug in.",
                checked = settings.chargingEnabled,
                onChange = { v -> IslandPreferences.update { it.copy(chargingEnabled = v) } }
            )
        }

        // ---- Calibration ---------------------------------------------------------------
        Spacer(Modifier.height(20.dp))
        SectionTitle("Calibration")
        CardBox {
            Text(
                text = "The pill is shown live at the top of your screen while this page is open. " +
                    "Move the sliders until it sits exactly over your camera cutout.",
                color = ColorMuted,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(12.dp))
            SliderRow(
                label = "X Offset",
                value = settings.xOffsetDp,
                min = IslandLimits.X_MIN,
                max = IslandLimits.X_MAX,
                onChange = { v -> IslandPreferences.update { it.copy(xOffsetDp = v) } }
            )
            SliderRow(
                label = "Y Offset",
                value = settings.yOffsetDp,
                min = IslandLimits.Y_MIN,
                max = IslandLimits.Y_MAX,
                onChange = { v -> IslandPreferences.update { it.copy(yOffsetDp = v) } }
            )
            SliderRow(
                label = "Pill Width",
                value = settings.pillWidthDp,
                min = IslandLimits.WIDTH_MIN,
                max = IslandLimits.WIDTH_MAX,
                onChange = { v -> IslandPreferences.update { it.copy(pillWidthDp = v) } }
            )
            SliderRow(
                label = "Pill Height",
                value = settings.pillHeightDp,
                min = IslandLimits.HEIGHT_MIN,
                max = IslandLimits.HEIGHT_MAX,
                onChange = { v -> IslandPreferences.update { it.copy(pillHeightDp = v) } }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    val d = IslandSettings()
                    IslandPreferences.update {
                        it.copy(
                            xOffsetDp = d.xOffsetDp,
                            yOffsetDp = d.yOffsetDp,
                            pillWidthDp = d.pillWidthDp,
                            pillHeightDp = d.pillHeightDp
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Reset calibration")
            }
        }

        // ---- Crash log -----------------------------------------------------------------
        Spacer(Modifier.height(20.dp))
        SectionTitle("Crash log")
        CardBox {
            Text(
                text = if (hasLog) {
                    "A crash or error was recorded. Copy it and paste it to Claude to get it fixed."
                } else {
                    "No crashes recorded. If the app ever crashes, the log will appear here after you reopen it."
                },
                color = if (hasLog) ColorOrange else ColorMuted,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { copyCrashLog(context) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Copy Last Crash Log")
            }
            if (hasLog) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        CrashLogger.clear(context)
                        logTick++
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Clear log")
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------------------------------
// Building blocks
// ---------------------------------------------------------------------------------------

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text.uppercase(),
        color = ColorMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

@Composable
private fun CardBox(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ColorCard)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String, good: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = Color.White, fontSize = 15.sp)
        Text(
            text = value,
            color = if (good) ColorGreen else ColorOrange,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun PermissionCard(
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    tag: String,
    onAction: () -> Unit
) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = if (granted) ColorGreen else ColorOrange,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (granted) "Done" else tag,
                color = if (granted) ColorGreen else ColorMuted,
                fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(text = description, color = ColorMuted, fontSize = 13.sp)
        if (!granted) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlign
