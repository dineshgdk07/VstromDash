package dev.gdk.bumblebee.safety

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.bike.BikeProfile
import dev.gdk.bumblebee.ride.SosField
import dev.gdk.bumblebee.ride.SosTemplate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.DateFormat
import java.util.Date

/** Where a crash alert stands. */
data class CrashAlertState(
    val secondsLeft: Int,
    val sent: Boolean = false,
    val sentTo: Int = 0,
    /** Why help can't be texted, shown on the alarm so the rider knows. */
    val problem: String? = null,
    /** A practice run from Settings: contacts get a TEST text, never a real alert. */
    val test: Boolean = false,
)

/**
 * Best-effort safety aid, not a certified emergency device.
 *
 * Owns the countdown, the alarm sound and the SMS, so they run from the bike service whether or
 * not the alarm screen manages to open. The screen and a full-screen notification both offer
 * "I'm OK". When the countdown ends, the saved contacts get a text with the location.
 */
object CrashAlert {
    const val CHANNEL = "crash_alarm"
    private const val NOTIFICATION_ID = 7_301

    private val _state = MutableStateFlow<CrashAlertState?>(null)
    val state: StateFlow<CrashAlertState?> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    /** Keeps the countdown ticking with the screen off; Handler delays pause in deep sleep. */
    private var wake: PowerManager.WakeLock? = null
    private var appContext: Context? = null
    private var speedBefore = 0
    private var lat: Double? = null
    private var lng: Double? = null

    private val tick = object : Runnable {
        override fun run() {
            val s = _state.value ?: return
            val ctx = appContext ?: return
            if (s.secondsLeft <= 1) {
                sendHelp(ctx)
                return
            }
            _state.value = s.copy(secondsLeft = s.secondsLeft - 1)
            main.postDelayed(this, 1_000L)
        }
    }

    fun start(context: Context, speedBeforeKmh: Int, lat: Double?, lng: Double?, test: Boolean = false) {
        if (_state.value != null) return
        val ctx = context.applicationContext
        // Each text's real outcome refreshes the alarm notification.
        SmsDelivery.onChange = { if (_state.value?.sent == true) notifyAlarm(ctx) }
        appContext = ctx
        speedBefore = speedBeforeKmh
        this.lat = lat
        this.lng = lng
        val countdown = dev.gdk.bumblebee.dev.AdvancedPrefs(ctx).crashCountdownS
        dev.gdk.bumblebee.dev.DevLog.d("crash", "alarm started${if (test) " (practice)" else ""}, ${countdown}s, ${speedBeforeKmh} km/h before")
        _state.value = CrashAlertState(countdown, problem = problem(ctx), test = test)
        wake = runCatching {
            ctx.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bumblebee:crashalarm")
                ?.apply {
                    setReferenceCounted(false)
                    acquire((countdown + 60) * 1_000L)
                }
        }.getOrNull()
        tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull()
        tone?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK)
        vibrate(ctx)
        notifyAlarm(ctx)
        // Opens straight away when Android allows it; the full-screen notification covers the rest.
        runCatching { ctx.startActivity(CrashAlarmActivity.intent(ctx)) }
        main.postDelayed(tick, 1_000L)
    }

    /**
     * The rider is fine. Any text still waiting to be retried is dropped, so a crash alert can't
     * go out after "I'm OK"; anyone it may already have reached gets told they're fine.
     */
    fun cancel(context: Context) {
        val s = _state.value ?: return
        val ctx = context.applicationContext
        main.removeCallbacks(tick)
        stopNoise(ctx)
        releaseWake()
        // Stop retries first, then follow up only with the people the alert may have reached.
        val reached = SmsDelivery.stopAndReached()
        if (s.sent && !s.test && reached.isNotEmpty()) text(ctx, followUp = true, to = reached)
        _state.value = null
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** Skip the countdown. */
    fun sendNow(context: Context) {
        if (_state.value?.sent != false) return
        main.removeCallbacks(tick)
        sendHelp(context.applicationContext)
    }

    private fun sendHelp(ctx: Context) {
        // Counts every contact the phone is now following, including ones waiting to retry, so
        // the alarm reports the real outcome instead of "couldn't send" while a retry is queued.
        val count = text(ctx, followUp = false, test = _state.value?.test == true)
        stopNoise(ctx)
        releaseWake()
        val s = _state.value ?: return
        _state.value = s.copy(
            secondsLeft = 0,
            sent = count > 0,
            sentTo = count,
            problem = if (count > 0) null else (problem(ctx) ?: "Couldn't send the text"),
        )
        notifyAlarm(ctx)
    }

    /** What stops an alert from going out, or null when it can. */
    fun problem(ctx: Context): String? {
        val app = ctx.applicationContext as DashApp
        return when {
            numbers(app).isEmpty() -> "No emergency numbers saved in Settings"
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED ->
                "SMS permission is off, so no one can be texted"
            else -> null
        }
    }

    fun numbers(app: DashApp): List<String> =
        app.prefs.emergencyContacts.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.take(3)

    /**
     * Texts every contact (or just [to]); returns how many the phone is now sending to or
     * retrying, which [SmsDelivery.status] then follows to the real outcome.
     */
    fun text(ctx: Context, followUp: Boolean, test: Boolean = false, to: List<String>? = null): Int {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return 0
        val app = ctx.applicationContext as DashApp
        val numbers = to ?: numbers(app)
        if (numbers.isEmpty()) return 0
        // The freshest fix wins: GPS may have caught up since the impact.
        val fix = app.latestGps.value
        val la = fix?.lat ?: lat
        val ln = fix?.lng ?: lng
        val map = if (la == null || ln == null) "location unavailable" else "https://maps.google.com/?q=$la,$ln"
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
        val profile = BikeProfile(ctx)
        val alert = SosTemplate.render(
            profile.sosTemplate.takeIf { SosTemplate.problems(it).isEmpty() } ?: SosTemplate.DEFAULT,
            mapOf(
                SosField.NAME to app.prefs.riderName,
                SosField.LOCATION to map,
                SosField.TIME to time,
                SosField.SPEED to speedBefore.takeIf { it > 0 }?.let { "$it km/h" },
                SosField.BIKE to "V-Strom 250 SX (${profile.variant.label})",
                SosField.REG to profile.regNo,
                SosField.BLOOD to app.prefs.bloodGroup,
                SosField.NOTE to app.prefs.medicalNote,
            ),
        )
        val body = when {
            test -> "TEST from Bumblebee, not an emergency. A real alert would read: $alert"
            followUp -> "Update: ${app.prefs.riderName} is OK. Please ignore the earlier crash alert."
            else -> alert
        }
        // Sent in parts (a location and notes make it longer than one SMS), and followed until
        // the network takes each one, retrying where there's no signal.
        return SmsDelivery.send(ctx, numbers, body)
    }

    /** What the alarm says about the texts: confirmed, still trying, or failed. */
    fun deliveryLine(s: CrashAlertState, d: SmsDelivery.Status? = SmsDelivery.status.value): String {
        val who = { n: Int -> "$n contact${if (n == 1) "" else "s"}" }
        val what = if (s.test) "a TEST text" else "your location"
        return when {
            d == null || d.total == 0 -> "Texted ${who(s.sentTo)} with $what."
            d.sent == d.total -> "Texted ${who(d.sent)} with $what."
            d.failed > 0 && d.done -> "Sent to ${d.sent} of ${d.total}. Couldn't reach ${who(d.failed)}: ${d.reason ?: "the phone couldn't send it"}. Call for help if you can."
            d.retrying > 0 -> "Sent to ${d.sent} of ${d.total}. Still trying ${who(d.total - d.sent)} (${d.reason ?: "waiting for the network"})."
            else -> "Sending to ${who(d.total)}…"
        }
    }

    private fun vibrate(ctx: Context) {
        val vibrator = ctx.getSystemService(Vibrator::class.java) ?: return
        val pattern = longArrayOf(0, 800, 400)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, 0)
            }
        }
    }

    private fun releaseWake() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
    }

    private fun stopNoise(ctx: Context) {
        tone?.stopTone()
        tone?.release()
        tone = null
        runCatching { ctx.getSystemService(Vibrator::class.java)?.cancel() }
    }

    private fun notifyAlarm(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Crash alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Full-screen alarm after a possible crash"
                    setBypassDnd(true)
                    setSound(null, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                },
            )
        }
        val s = _state.value ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(ctx, 0, CrashAlarmActivity.intent(ctx), flags)
        val ok = PendingIntent.getActivity(ctx, 1, CrashAlarmActivity.intent(ctx).setAction(CrashAlarmActivity.ACTION_OK), flags)
        val builder = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(open)
            .addAction(0, "I'm OK", ok)
        if (s.sent) {
            builder.setContentTitle("Help alerted")
                .setContentText(deliveryLine(s) + " Tap I'm OK to tell them you're fine.")
                .setStyle(NotificationCompat.BigTextStyle().bigText(deliveryLine(s) + " Tap I'm OK to tell them you're fine."))
        } else {
            builder.setContentTitle("Possible crash. Are you OK?")
                .setContentText(s.problem ?: "Emergency contacts will be texted in ${s.secondsLeft} s unless you tap I'm OK.")
                .setFullScreenIntent(open, true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() + s.secondsLeft * 1_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) builder.setChronometerCountDown(true)
        }
        runCatching { nm.notify(NOTIFICATION_ID, builder.build()) }
    }
}
