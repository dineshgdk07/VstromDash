package dev.gdk.bumblebee.ui.garage

import dev.gdk.bumblebee.ui.components.StatusHaptics
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource
import dev.gdk.bumblebee.ui.bike.EmergencyContactsEditor
import dev.gdk.bumblebee.ui.bike.SosTemplateEditor
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import dev.gdk.bumblebee.ui.components.ForgeSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gdk.bumblebee.ui.components.ChunkyButton
import dev.gdk.bumblebee.ui.components.ChunkyStyle
import dev.gdk.bumblebee.ui.components.ForgeTopBar
import dev.gdk.bumblebee.ui.components.ListRow
import dev.gdk.bumblebee.ui.components.ListRowChevron
import dev.gdk.bumblebee.ui.components.PillChip
import dev.gdk.bumblebee.ui.components.MotionLevel
import dev.gdk.bumblebee.ui.components.MotionSettings
import dev.gdk.bumblebee.ui.components.SectionCard
import dev.gdk.bumblebee.ui.components.SectionLabel
import dev.gdk.bumblebee.ui.theme.Danger
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.TextPrimary
import dev.gdk.bumblebee.ui.theme.TextSecondary

@Composable
fun GarageSettingsScreen(
    onBack: () -> Unit,
    onOpenProfile: () -> Unit = {},
    model: GarageSettingsViewModel = viewModel(),
) {
    val state by model.ui.collectAsStateWithLifecycle()
    StatusHaptics(state.status)
    val context = LocalContext.current
    var advanced by rememberSaveable { mutableStateOf(false) }
    if (advanced) {
        BackHandler { advanced = false }
        AdvancedScreen(onBack = { advanced = false })
        return
    }
    var permissionTick by remember { mutableIntStateOf(0) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.values.all { it }) model.startScan()
    }
    val smsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        model.onTestSosPermission(granted)
        permissionTick += 1
    }
    val smsSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionTick += 1
    }
    RefreshOnResume {
        model.refreshEconomics()
        model.refreshProfile()
        permissionTick += 1
    }
    val appGranted = remember(permissionTick, context) { runtimePermissionsGranted(context) }
    val locationOn = remember(permissionTick, context) { locationEnabled(context) }
    val notificationsOn = remember(permissionTick, context) { notificationListenerEnabled(context) }
    val batteryFree = remember(permissionTick, context) { batteryUnrestricted(context) }
    val smsGranted = remember(permissionTick, context) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    }
    val fullScreenOk = remember(permissionTick, context) { fullScreenAllowed(context) }

    // A downloaded APK on Android 13+ has SMS and notification access locked until the rider
    // unlocks them; these guides walk through it, then ask again.
    var smsGuide by remember { mutableStateOf<(() -> Unit)?>(null) }
    var accessGuide by remember { mutableStateOf(false) }
    fun askSms(ask: () -> Unit) {
        if (!smsGranted && dev.gdk.bumblebee.ui.components.RestrictedSettings.applies(context)) smsGuide = ask else ask()
    }
    smsGuide?.let { ask ->
        dev.gdk.bumblebee.ui.components.RestrictedSettingsGuide(
            context,
            "SMS",
            onTry = ask,
            onUnlocked = {
                smsGuide = null
                ask()
            },
            onDismiss = { smsGuide = null },
        )
    }
    if (accessGuide) {
        dev.gdk.bumblebee.ui.components.RestrictedSettingsGuide(
            context,
            "notification access",
            onTry = { dev.gdk.bumblebee.ui.components.openNotificationAccess(context) },
            onUnlocked = {
                accessGuide = false
                dev.gdk.bumblebee.ui.components.openNotificationAccess(context)
            },
            onDismiss = { accessGuide = false },
        )
    }

    fun requestThenScan() {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (perms.isEmpty()) model.startScan()
        else permissionLauncher.launch(perms.toTypedArray())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ForgeTopBar(title = "Settings", onBack = onBack)
        if (state.status.isNotBlank()) {
            Text(state.status, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        SectionCard(header = { SectionLabel(text = "Bike profile") }) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).clickable(onClick = onOpenProfile),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painter = painterResource(state.variant.image),
                    contentDescription = state.variant.label,
                    modifier = Modifier.size(width = 96.dp, height = 62.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(state.variant.label, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Text(
                        listOf(state.regNo.ifBlank { "No reg no yet" }, state.riderName).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                    Text("Colour, papers, ownership, contacts", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
                Text("Edit", style = MaterialTheme.typography.labelLarge, color = Lime)
            }
        }
        // One card for the bike link: where it stands, one button that does the next sensible
        // thing, and the rarer actions (scan for another bike, forget) as quiet links below.
        var confirmForget by remember { mutableStateOf(false) }
        if (confirmForget) {
            dev.gdk.bumblebee.ui.components.ChunkyDialog(
                title = "Forget this bike?",
                body = "The app stops linking to it until you scan and pick it again. Rides and logs stay.",
                dismissLabel = "Keep",
                confirmLabel = "Forget",
                onDismiss = { confirmForget = false },
                onConfirm = {
                    confirmForget = false
                    model.forgetBike()
                },
                confirmStyle = dev.gdk.bumblebee.ui.components.ChunkyDialogConfirmStyle.Danger,
            )
        }
        SectionCard(header = { SectionLabel(text = "Bike") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val linked = state.connection is dev.gdk.bumblebee.ble.ConnectionState.Ready
                val connecting = state.connection == dev.gdk.bumblebee.ble.ConnectionState.Connecting ||
                    state.connection == dev.gdk.bumblebee.ble.ConnectionState.Discovering
                val linkLine = when {
                    state.bikeMac == null -> "No bike saved yet"
                    linked -> "Connected"
                    connecting -> "Connecting…"
                    else -> "Not connected"
                }
                ListRow(
                    title = linkLine,
                    subtitle = state.bikeMac,
                    showDivider = false,
                )
                when {
                    state.bikeMac == null || state.scanning -> ChunkyButton(
                        text = if (state.scanning) "Stop scan" else "Find my bike",
                        onClick = { if (state.scanning) model.stopScan() else requestThenScan() },
                        style = ChunkyStyle.Lime,
                    )
                    linked || connecting -> ChunkyButton(text = "Disconnect", onClick = model::disconnectBike, style = ChunkyStyle.Outline)
                    else -> ChunkyButton(text = "Connect", onClick = model::connectSaved, style = ChunkyStyle.Lime)
                }
                if (state.bikeMac != null && !state.scanning) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            "Scan for another bike",
                            style = MaterialTheme.typography.labelLarge,
                            color = Lime,
                            modifier = Modifier
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { requestThenScan() }
                                .padding(vertical = 12.dp),
                        )
                        Text(
                            "Forget this bike",
                            style = MaterialTheme.typography.labelLarge,
                            color = Danger,
                            modifier = Modifier
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { confirmForget = true }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
                state.devices.forEach { bike ->
                    val label = buildString {
                        append(bike.name ?: bike.mac)
                        if (bike.looksLikeSuzuki) append("  · Suzuki")
                        if (bike.bonded) append("  · bonded")
                        if (bike.rssi != Int.MIN_VALUE) append("  · ${bike.rssi} dBm")
                    }
                    Text(
                        text = label,
                        color = TextPrimary,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { model.pair(bike.mac) }
                            .padding(vertical = 12.dp),
                    )
                }
                // Saved as you type, a moment after the last key.
                GarageField(state.riderName, model::setRiderName, "Rider name")
                LaunchedEffect(state.riderName) {
                    kotlinx.coroutines.delay(800)
                    model.autosaveRiderName()
                }
            }
        }
        SectionCard(header = { SectionLabel(text = "Reminders") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Notify overdue and due-soon items",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ForgeSwitch(checked = state.remindersEnabled, onCheckedChange = model::setRemindersEnabled)
                }
                GarageField(state.remindDays, model::setRemindDays, "Days ahead", KeyboardType.Number)
                GarageField(state.remindKm, model::setRemindKm, "Km ahead", KeyboardType.Number)
                // Saved as you type; a blank or partly typed number waits until it reads as one.
                LaunchedEffect(state.remindDays, state.remindKm) {
                    kotlinx.coroutines.delay(800)
                    model.autosaveReminders()
                }
                Text("Saved automatically.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
        SectionCard(header = { SectionLabel(text = "Ride") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "A stop inside the pause window stays one ride.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text("Pause window", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Off", 15 to "15", 30 to "30", 45 to "45", 60 to "60", 120 to "120").forEach { (min, label) ->
                        PillChip(text = label, selected = state.pauseWindowMin == min, onClick = { model.setPauseWindow(min) })
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Auto-connect when I turn on the bike",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ForgeSwitch(checked = state.autoConnect, onCheckedChange = model::setAutoConnect)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Share prompt after record rides",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ForgeSwitch(checked = state.sharePrompt, onCheckedChange = model::setSharePrompt)
                }
                ChunkyButton(text = "Do not auto-connect today", onClick = model::skipAutoConnectToday, style = ChunkyStyle.Outline)
                Text(
                    "On Xiaomi, Oppo and similar phones, allow Autostart and set battery to No restrictions, or the link dies with the screen off.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        SectionCard(header = { SectionLabel(text = "Crash alerts") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Watch for crashes while riding",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ForgeSwitch(checked = state.crashDetection, onCheckedChange = model::setCrashDetection)
                }
                Text(
                    "Alarms only when a hard impact above 20 km/h is followed by a stop, no riding for a while, and the phone ending up turned over (the bike or you are down). A bump and a red light won't do it. You get ${dev.gdk.bumblebee.dev.AdvancedPrefs(context).crashCountdownS} s to tap I'm OK before your contacts are texted with your location. A best-effort aid, not a certified emergency device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text("Sensitivity", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("LOW" to "Low", "NORMAL" to "Normal", "HIGH" to "High").forEach { (level, label) ->
                        PillChip(
                            text = label,
                            selected = state.crashSensitivity == level,
                            onClick = { model.setCrashSensitivity(level) },
                        )
                    }
                }
                Text(
                    when (state.crashSensitivity) {
                        "LOW" -> "Fewest alarms. Needs a clear fall with the phone ending up turned over."
                        "HIGH" -> "Catches softer falls and gentler tilts. More chance of a false alarm."
                        else -> "Needs a fall, or one very hard hit. Recommended."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text("Emergency contacts", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                EmergencyContactsEditor(state.contacts, model::setContacts)
                GarageField(state.bloodGroup, model::setBloodGroup, "Blood group")
                GarageField(state.medicalNote, model::setMedicalNote, "Medical note", singleLine = false)
                ChunkyButton(
                    text = "Save blood group and note",
                    onClick = {
                        model.saveSafety()
                        if (!smsGranted) askSms { smsSaveLauncher.launch(Manifest.permission.SEND_SMS) }
                    },
                    style = ChunkyStyle.Lime,
                )
                Text("What they receive", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                SosTemplateEditor(state.sosTemplate, model::saveSosTemplate)
                PermissionRow("SMS to contacts", smsGranted) {
                    askSms { smsSaveLauncher.launch(Manifest.permission.SEND_SMS) }
                }
                PermissionRow("Alarm over the lock screen", fullScreenOk, last = true) {
                    openFullScreenSettings(context)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        ChunkyButton(text = "Practice alarm", onClick = model::practiceAlarm, compact = true, style = ChunkyStyle.Outline)
                    }
                    Box(Modifier.weight(1f)) {
                        ChunkyButton(
                            text = "Test SMS",
                            onClick = { askSms { smsLauncher.launch(Manifest.permission.SEND_SMS) } },
                            compact = true,
                            style = ChunkyStyle.Outline,
                        )
                    }
                }
                Text(
                    "Practice runs the real alarm; when it ends, contacts get a text marked TEST. On Xiaomi, also allow \"Display pop-up windows while running in the background\" and \"Show on lock screen\" for Bumblebee, or the alarm may only show as a notification.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        SectionCard(header = { SectionLabel(text = "Fuel") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    state.rangeKm?.let { "est. range  ${it.toInt()} km" } ?: "Range after bar drops on linked rides.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                )
                Text(
                    buildString {
                        append(state.tankKmPerL?.let { "est. ${"%.1f".format(it)} km/L" } ?: "Tank km/L after two fills")
                        append("  ·  ")
                        append(state.rupeesPerKm?.let { "₹${"%.2f".format(it)}/km" } ?: "₹/km after priced fills")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        dev.gdk.bumblebee.ui.journey.NavigationSettingsCard()
        SectionCard(header = { SectionLabel(text = "Cluster nav") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Turn arrows on the bike come from Google Maps notifications, not a Maps API. Leave this on while riding with Maps in the background.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Maps notifications → cluster",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ForgeSwitch(checked = state.mapsNavToCluster, onCheckedChange = model::setMapsNavToCluster)
                }
            }
        }
        SectionCard(header = { SectionLabel(text = "Permissions") }) {
            Column(Modifier.padding(top = 4.dp)) {
                PermissionRow("App permissions", appGranted) {
                    val uri = Uri.fromParts("package", context.packageName, null)
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                }
                PermissionRow("Location", locationOn) {
                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                PermissionRow("Notification access", notificationsOn) {
                    if (!notificationsOn && dev.gdk.bumblebee.ui.components.RestrictedSettings.applies(context)) accessGuide = true
                    else context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                PermissionRow("Battery optimisation", batteryFree, last = true) {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
        SectionCard(header = { SectionLabel(text = "Motion") }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val motion by remember { MotionSettings.flow(context) }.collectAsState()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MotionLevel.entries.forEach { level ->
                        PillChip(
                            text = level.label,
                            selected = motion == level,
                            onClick = { MotionSettings.set(context, level) },
                        )
                    }
                }
                Text(motion.help, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
        SectionCard {
            ListRow(
                title = "Advanced",
                subtitle = "Nav and alarm tuning, map storage, data clean-up",
                onClick = { advanced = true },
                showDivider = false,
                trailing = { ListRowChevron() },
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    last: Boolean = false,
    onClick: () -> Unit,
) {
    ListRow(
        title = title,
        onClick = onClick,
        showDivider = !last,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (granted) "Granted" else "Denied",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (granted) Lime else Danger,
                )
                ListRowChevron()
            }
        },
    )
}

private fun runtimePermissionsGranted(context: android.content.Context): Boolean {
    val perms = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        add(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    return perms.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}

private fun locationEnabled(context: android.content.Context): Boolean {
    val manager = context.getSystemService(LocationManager::class.java) ?: return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        manager.isLocationEnabled
    } else {
        runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }
}

private fun notificationListenerEnabled(context: android.content.Context): Boolean {
    val flat = runCatching {
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
    }.getOrNull() ?: return false
    return flat.contains(context.packageName)
}

/** Android 14 lets people turn off full-screen alarms per app; earlier versions always allow it. */
private fun fullScreenAllowed(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < 34) return true
    val nm = context.getSystemService(android.app.NotificationManager::class.java) ?: return false
    return nm.canUseFullScreenIntent()
}

private fun openFullScreenSettings(context: android.content.Context) {
    val intent = if (Build.VERSION.SDK_INT >= 34) {
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }
    runCatching { context.startActivity(intent) }
}

private fun batteryUnrestricted(context: android.content.Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}
