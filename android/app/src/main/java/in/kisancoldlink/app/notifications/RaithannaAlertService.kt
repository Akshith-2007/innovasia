package `in`.kisancoldlink.app.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import `in`.kisancoldlink.app.MainActivity
import `in`.kisancoldlink.app.R
import `in`.kisancoldlink.app.domain.model.AppLanguage
import `in`.kisancoldlink.app.domain.model.StorageAlertKind
import `in`.kisancoldlink.app.core.utils.localized
import `in`.kisancoldlink.app.domain.model.AlertStatus
import `in`.kisancoldlink.app.domain.repository.AlertRepository
import `in`.kisancoldlink.app.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

const val EXTRA_INCOMING_ALERT = "incoming_raithanna_alert"
const val EXTRA_STORAGE_ALERT = "incoming_storage_alert"
private const val SERVICE_CHANNEL = "raithanna_service"
private const val CALL_CHANNEL = "raithanna_calls_v1"
private const val SERVICE_NOTIFICATION = 2001
const val CALL_NOTIFICATION = 2002
private const val POLL_MS = 10_000L

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AlertEntryPoint {
    fun sessions(): SessionRepository
    fun alerts(): AlertRepository
    fun storage(): `in`.kisancoldlink.app.domain.repository.StorageRepository
}

/**
 * Always-on foreground service (ADR-033): polls the backend every 10 s for the admin's Raithanna alert and rings
 * with a full-screen incoming-call notification. Runs only while a farmer lot is selected on this phone.
 */
class RaithannaAlertService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val watcher = AlertWatcher()
    private val storageWatcher = StorageAlertWatcher()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val deps = EntryPointAccessors.fromApplication(applicationContext, AlertEntryPoint::class.java)
        val ctx = applicationContext.localized(runBlocking { deps.sessions().language.first() })
        AlertNotifications.ensureChannels(ctx)
        ServiceCompat.startForeground(
            this, SERVICE_NOTIFICATION, AlertNotifications.serviceNotification(ctx),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        intent?.getStringExtra(EXTRA_HANDLED)?.let { watcher.handled(it); storageWatcher.seen(it, System.currentTimeMillis()) }
        if (loop?.isActive != true) loop = scope.launch { poll(deps) }
        return START_STICKY
    }

    private suspend fun poll(deps: AlertEntryPoint) {
        while (scope.isActive) {
            val adminPw = deps.sessions().adminPassword.first()
            if (adminPw != null) {
                pollStorage(deps, adminPw)
                delay(POLL_MS)
                continue
            }
            val session = deps.sessions().session.first()
            if (session == null) {
                stopSelf()
                return
            }
            // Network errors are ignored: the next poll tries again; nothing rings without a real alert.
            deps.alerts().current(session).onSuccess { alert ->
                val ctx = applicationContext.localized(deps.sessions().language.first())
                when (val a = watcher.onPoll(alert)) {
                    is AlertWatcher.Action.Ring -> {
                        deps.alerts().report(session, a.alertId, AlertStatus.RINGING)
                        AlertNotifications.showIncoming(ctx, a.alertId)
                        // With "display over other apps", open the call screen directly, whatever app is in front.
                        if (CallPermissions.overlay(ctx)) openCallScreen(a.alertId)
                    }
                    is AlertWatcher.Action.StopRinging -> AlertNotifications.cancelIncoming(ctx)
                    AlertWatcher.Action.None -> Unit
                }
            }
            delay(POLL_MS)
        }
    }

    /** Storage admin (ADR-034): critical chamber alerts ring like a call; re-ring every 5 min until acknowledged. */
    private suspend fun pollStorage(deps: AlertEntryPoint, password: String) {
        deps.storage().alerts(password).onSuccess { active ->
            val due = storageWatcher.due(active, System.currentTimeMillis()).firstOrNull() ?: return
            val ctx = applicationContext.localized(deps.sessions().language.first())
            AlertNotifications.showIncoming(ctx, due.id, storageKind = due.kind)
            if (CallPermissions.overlay(ctx)) openCallScreen(due.id, EXTRA_STORAGE_ALERT)
        }
    }

    private fun openCallScreen(alertId: String, extra: String = EXTRA_INCOMING_ALERT) {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(extra, alertId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            // Background start refused: the full-screen notification still rings.
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_HANDLED = "handled_alert"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RaithannaAlertService::class.java))
        }

        /** Tell the running service the farmer already answered/declined this alert on screen. */
        fun markHandled(context: Context, alertId: String) {
            ContextCompat.startForegroundService(context,
                Intent(context, RaithannaAlertService::class.java).putExtra(EXTRA_HANDLED, alertId))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RaithannaAlertService::class.java))
        }
    }
}

/** Restarts the service after a reboot or app update when a lot is selected. */
class AlertBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val deps = EntryPointAccessors.fromApplication(context.applicationContext, AlertEntryPoint::class.java)
        if (runBlocking { deps.sessions().role.first() } != null) RaithannaAlertService.start(context)
    }
}

object AlertNotifications {
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(SERVICE_CHANNEL, context.getString(R.string.alert_service_channel),
            NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(CALL_CHANNEL, context.getString(R.string.alert_call_channel),
            NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600, 800)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
    }

    fun serviceNotification(context: Context): Notification =
        NotificationCompat.Builder(context, SERVICE_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(context.getString(R.string.notification_title))
            .setContentText(context.getString(R.string.alert_service_text))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(open(context, null, 10))
            .build()

    private fun open(context: Context, alertId: String?, code: Int, extra: String = EXTRA_INCOMING_ALERT): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            if (alertId != null) putExtra(extra, alertId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun showIncoming(context: Context, alertId: String, storageKind: `in`.kisancoldlink.app.domain.model.StorageAlertKind? = null) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        ensureChannels(context)
        val pi = if (storageKind == null) open(context, alertId, 11) else open(context, alertId, 12, EXTRA_STORAGE_ALERT)
        val n = NotificationCompat.Builder(context, CALL_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(context.getString(if (storageKind == null) R.string.incoming_title else R.string.storage_alert_title))
            .setContentText(if (storageKind == null) context.getString(R.string.incoming_text) else context.getString(storageAlertText(storageKind)))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(pi, true) // lock screen / screen off: opens the incoming-call screen
            .setContentIntent(pi)
            .setOngoing(true)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build().apply { flags = flags or Notification.FLAG_INSISTENT } // ringtone repeats until answered
        try {
            NotificationManagerCompat.from(context).notify(CALL_NOTIFICATION, n)
        } catch (_: SecurityException) {
            // notification permission revoked meanwhile
        }
    }

    fun cancelIncoming(context: Context) = NotificationManagerCompat.from(context).cancel(CALL_NOTIFICATION)
}

fun storageAlertText(kind: `in`.kisancoldlink.app.domain.model.StorageAlertKind): Int = when (kind) {
    `in`.kisancoldlink.app.domain.model.StorageAlertKind.CHAMBER_HOT -> R.string.alert_chamber_hot
    `in`.kisancoldlink.app.domain.model.StorageAlertKind.COOLING_FAULT -> R.string.alert_cooling_fault
    `in`.kisancoldlink.app.domain.model.StorageAlertKind.OFFLINE -> R.string.alert_offline
    `in`.kisancoldlink.app.domain.model.StorageAlertKind.FAILSAFE -> R.string.alert_failsafe
}

/** Bundled clip generated once with Azure (backend/scripts/generate_alert_audio.py), in the app language. */
fun storageAlertClip(kind: StorageAlertKind, language: AppLanguage): Int = when (kind) {
    StorageAlertKind.CHAMBER_HOT -> when (language) {
        AppLanguage.TELUGU -> R.raw.alert_chamber_hot_te; AppLanguage.KANNADA -> R.raw.alert_chamber_hot_kn
        AppLanguage.HINDI -> R.raw.alert_chamber_hot_hi; AppLanguage.ENGLISH -> R.raw.alert_chamber_hot_en
    }
    StorageAlertKind.COOLING_FAULT -> when (language) {
        AppLanguage.TELUGU -> R.raw.alert_cooling_fault_te; AppLanguage.KANNADA -> R.raw.alert_cooling_fault_kn
        AppLanguage.HINDI -> R.raw.alert_cooling_fault_hi; AppLanguage.ENGLISH -> R.raw.alert_cooling_fault_en
    }
    StorageAlertKind.OFFLINE -> when (language) {
        AppLanguage.TELUGU -> R.raw.alert_offline_te; AppLanguage.KANNADA -> R.raw.alert_offline_kn
        AppLanguage.HINDI -> R.raw.alert_offline_hi; AppLanguage.ENGLISH -> R.raw.alert_offline_en
    }
    StorageAlertKind.FAILSAFE -> when (language) {
        AppLanguage.TELUGU -> R.raw.alert_failsafe_te; AppLanguage.KANNADA -> R.raw.alert_failsafe_kn
        AppLanguage.HINDI -> R.raw.alert_failsafe_hi; AppLanguage.ENGLISH -> R.raw.alert_failsafe_en
    }
}
