package dev.gdk.bumblebee.ui.garage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.ble.BikeBridgeService
import dev.gdk.bumblebee.ble.ConnectionState
import dev.gdk.bumblebee.ble.android.BlePermissions
import dev.gdk.bumblebee.ble.android.BleScanner
import dev.gdk.bumblebee.ble.android.DiscoveredBike
import dev.gdk.bumblebee.garage.GarageReminders
import dev.gdk.bumblebee.bike.BikeProfile
import dev.gdk.bumblebee.bike.BikeVariant
import dev.gdk.bumblebee.bike.EmergencyContact
import dev.gdk.bumblebee.safety.CrashAlert
import dev.gdk.bumblebee.ui.share.SharePrefs
import dev.gdk.bumblebee.nav.MapsNavSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class GarageSettingsUiState(
    val connection: ConnectionState = ConnectionState.Idle,
    val bikeMac: String? = null,
    val riderName: String = "RIDER",
    val scanning: Boolean = false,
    val devices: List<DiscoveredBike> = emptyList(),
    val status: String = "",
    val tankKmPerL: Double? = null,
    val rupeesPerKm: Double? = null,
    val rangeKm: Double? = null,
    val mapsNavToCluster: Boolean = true,
    val remindersEnabled: Boolean = true,
    val remindDays: String = "14",
    val remindKm: String = "200",
    val pauseWindowMin: Int = 45,
    val autoConnect: Boolean = true,
    val sharePrompt: Boolean = true,
    val sosContacts: String = "",
    val crashSensitivity: String = "NORMAL",
    val crashDetection: Boolean = true,
    val contacts: List<EmergencyContact> = emptyList(),
    val sosTemplate: String = "",
    val variant: BikeVariant = BikeVariant.YELLOW,
    val regNo: String = "",
    val bloodGroup: String = "",
    val medicalNote: String = "",
)

class GarageSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DashApp
    private val scanner = BleScanner(application)
    private val _ui = MutableStateFlow(fromPrefs())
    val ui: StateFlow<GarageSettingsUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            app.connection.collect { connection ->
                _ui.update { it.copy(connection = connection, bikeMac = app.prefs.bikeMac) }
            }
        }
        viewModelScope.launch {
            scanner.results.collect { map ->
                val sorted = map.values.sortedWith(
                    compareByDescending<DiscoveredBike> { it.looksLikeSuzuki }
                        .thenByDescending { it.rssi },
                )
                _ui.update { it.copy(devices = sorted) }
            }
        }
        refreshEconomics()
    }

    fun refreshEconomics() {
        val fuel = app.latestTelemetry.value?.fuelBars
        val odo = app.latestTelemetry.value?.odometerKm
        viewModelScope.launch {
            val snap = reloadGarage(app, fuel, odo)
            _ui.update {
                it.copy(
                    tankKmPerL = snap.tankKmPerL,
                    rupeesPerKm = snap.rupeesPerKm,
                    rangeKm = snap.rangeKm,
                )
            }
        }
    }

    fun setRiderName(value: String) { _ui.update { it.copy(riderName = value) } }

    fun saveRiderName() {
        val name = _ui.value.riderName.trim().ifBlank { "RIDER" }
        app.prefs.riderName = name
        _ui.update { it.copy(riderName = name, status = "Rider name saved.") }
    }

    /** Saves the typed name once it's settled; a blank field waits rather than becoming "RIDER". */
    fun autosaveRiderName() {
        val name = _ui.value.riderName.trim()
        if (name.isEmpty() || name == app.prefs.riderName) return
        app.prefs.riderName = name
        _ui.update { it.copy(status = "Rider name saved.") }
    }

    fun setRemindersEnabled(on: Boolean) {
        app.prefs.remindersEnabled = on
        _ui.update { it.copy(remindersEnabled = on, status = if (on) "Reminders on." else "Reminders off.") }
    }

    fun setRemindDays(value: String) { _ui.update { it.copy(remindDays = value) } }
    fun setRemindKm(value: String) { _ui.update { it.copy(remindKm = value) } }

    /** Saves the reminder window once both fields read as numbers and something changed. */
    fun autosaveReminders() {
        val days = _ui.value.remindDays.toIntOrNull()?.takeIf { it in 1..365 } ?: return
        val km = _ui.value.remindKm.toIntOrNull()?.takeIf { it in 1..20_000 } ?: return
        if (days == app.prefs.remindDays && km == app.prefs.remindKm) return
        app.prefs.remindDays = days
        app.prefs.remindKm = km
        app.prefs.lastReminderStamp = ""
        _ui.update { it.copy(status = "Remind $days days or $km km ahead.") }
    }

    fun saveReminders() {
        app.prefs.remindDays = _ui.value.remindDays.toIntOrNull() ?: 14
        app.prefs.remindKm = _ui.value.remindKm.toIntOrNull() ?: 200
        app.prefs.lastReminderStamp = ""
        _ui.update {
            it.copy(
                remindDays = app.prefs.remindDays.toString(),
                remindKm = app.prefs.remindKm.toString(),
                status = "Remind ${app.prefs.remindDays} days or ${app.prefs.remindKm} km ahead.",
            )
        }
        viewModelScope.launch { GarageReminders.refresh(app) }
    }

    fun startScan() {
        if (!scanner.start()) {
            val status = if (BlePermissions.canScan(getApplication())) {
                "Couldn't start the scan. Is Bluetooth on?"
            } else {
                "Allow Nearby devices to find your bike."
            }
            _ui.update { it.copy(scanning = false, status = status) }
            return
        }
        _ui.update { it.copy(scanning = true, status = "Scanning…") }
    }

    fun stopScan() {
        scanner.stop()
        _ui.update { it.copy(scanning = false) }
    }

    fun pair(mac: String) {
        stopScan()
        app.prefs.bikeMac = mac
        _ui.update { it.copy(bikeMac = mac, status = "Connecting $mac") }
        BikeBridgeService.connect(getApplication(), mac)
    }

    fun connectSaved() {
        val mac = app.prefs.bikeMac ?: return
        pair(mac)
    }

    fun disconnectBike() {
        BikeBridgeService.stop(getApplication())
        _ui.update { it.copy(status = "Disconnecting…") }
    }

    fun forgetBike() {
        BikeBridgeService.stop(getApplication())
        app.prefs.bikeMac = null
        _ui.update { it.copy(bikeMac = null, status = "Saved bike cleared.") }
    }

    fun setPauseWindow(minutes: Int) {
        app.prefs.pauseWindowMin = minutes
        _ui.update { it.copy(pauseWindowMin = minutes) }
    }

    fun setAutoConnect(on: Boolean) {
        app.prefs.autoConnect = on
        _ui.update { it.copy(autoConnect = on, status = if (on) "Auto-connect is on." else "Auto-connect is off.") }
    }

    fun setSharePrompt(on: Boolean) {
        SharePrefs(getApplication()).promptEnabled = on
        _ui.update { it.copy(sharePrompt = on, status = if (on) "Share prompt is on." else "Share prompt is off.") }
    }

    fun skipAutoConnectToday() {
        app.prefs.skipAutoConnectDate = LocalDate.now().toString()
        _ui.update { it.copy(status = "Auto-connect is off for the rest of today.") }
    }

    fun setSosContacts(value: String) { _ui.update { it.copy(sosContacts = value) } }

    fun setContacts(value: List<EmergencyContact>) {
        val profile = BikeProfile(getApplication())
        profile.contacts = value
        _ui.update { it.copy(contacts = profile.contacts, sosContacts = app.prefs.emergencyContacts) }
    }

    fun saveSosTemplate(value: String) {
        BikeProfile(getApplication()).sosTemplate = value
        _ui.update { it.copy(sosTemplate = value, status = "Crash text saved.") }
    }

    /** Re-reads the bike profile after it was edited elsewhere. */
    fun refreshProfile() {
        val profile = BikeProfile(getApplication())
        _ui.update {
            it.copy(
                variant = profile.variant,
                regNo = profile.regNo,
                contacts = profile.contacts,
                riderName = app.prefs.riderName,
                bloodGroup = app.prefs.bloodGroup,
            )
        }
    }
    fun setCrashSensitivity(value: String) {
        app.prefs.crashSensitivity = value
        _ui.update { it.copy(crashSensitivity = value) }
    }
    fun setBloodGroup(value: String) { _ui.update { it.copy(bloodGroup = value) } }
    fun setMedicalNote(value: String) { _ui.update { it.copy(medicalNote = value) } }

    fun setCrashDetection(on: Boolean) {
        app.prefs.crashDetection = on
        _ui.update {
            it.copy(
                crashDetection = on,
                status = if (on) "Crash alerts on." else "Crash alerts off. Nothing will watch for falls.",
            )
        }
    }

    fun onTestSosPermission(granted: Boolean) {
        if (!granted) {
            _ui.update { it.copy(status = "SMS permission is needed, or crash alerts can't text anyone.") }
            return
        }
        saveContacts()
        if (CrashAlert.numbers(app).isEmpty()) {
            _ui.update { it.copy(status = "Add at least one emergency number first.") }
            return
        }
        val sent = CrashAlert.text(app, followUp = false, test = true)
        _ui.update { it.copy(status = "Test SMS sent to $sent contact${if (sent == 1) "" else "s"}.") }
    }

    /** Runs the real alarm screen, sound and countdown; contacts only get a TEST text. */
    fun practiceAlarm() {
        saveContacts()
        val gps = app.latestGps.value
        CrashAlert.start(app, speedBeforeKmh = 0, lat = gps?.lat, lng = gps?.lng, test = true)
    }

    /** Contacts save as they're edited; nothing left to write. */
    private fun saveContacts() = Unit

    fun saveSafety() {
        app.prefs.bloodGroup = _ui.value.bloodGroup.trim()
        app.prefs.medicalNote = _ui.value.medicalNote.trim()
        _ui.update {
            it.copy(
                sosContacts = app.prefs.emergencyContacts,
                status = "Safety details saved. This is a best-effort aid, not a certified emergency device.",
            )
        }
    }

    fun setMapsNavToCluster(enabled: Boolean) {
        app.prefs.mapsNavToCluster = enabled
        if (!enabled) MapsNavSource.clear()
        _ui.update {
            it.copy(
                mapsNavToCluster = enabled,
                status = if (enabled) {
                    "Cluster will follow Google Maps notifications. Maps APIs can wait."
                } else {
                    "Cluster nav from Maps notifications is off."
                },
            )
        }
    }

    override fun onCleared() {
        scanner.stop()
        super.onCleared()
    }

    private fun fromPrefs(): GarageSettingsUiState {
        return GarageSettingsUiState(
            connection = app.connection.value,
            bikeMac = app.prefs.bikeMac,
            riderName = app.prefs.riderName,
            mapsNavToCluster = app.prefs.mapsNavToCluster,
            remindersEnabled = app.prefs.remindersEnabled,
            remindDays = app.prefs.remindDays.toString(),
            remindKm = app.prefs.remindKm.toString(),
            pauseWindowMin = app.prefs.pauseWindowMin,
            autoConnect = app.prefs.autoConnect,
            sharePrompt = SharePrefs(getApplication()).promptEnabled,
            sosContacts = app.prefs.emergencyContacts,
            crashSensitivity = app.prefs.crashSensitivity,
            crashDetection = app.prefs.crashDetection,
            contacts = BikeProfile(getApplication()).contacts,
            sosTemplate = BikeProfile(getApplication()).sosTemplate,
            variant = BikeProfile(getApplication()).variant,
            regNo = BikeProfile(getApplication()).regNo,
            bloodGroup = app.prefs.bloodGroup,
            medicalNote = app.prefs.medicalNote,
        )
    }
}
