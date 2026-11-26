package `in`.kisancoldlink.app.notifications

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** What Raithanna needs to ring like a real call from the background (ADR-034). */
object CallPermissions {
    fun notifications(context: Context) = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** "Display over other apps": lets the service open the call screen while another app is in front. */
    fun overlay(context: Context) = Settings.canDrawOverlays(context)

    /** Android 14+: full-screen call screen over the lock screen. Earlier versions always allow it. */
    fun fullScreen(context: Context) = Build.VERSION.SDK_INT < 34 ||
        context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun allGranted(context: Context) = notifications(context) && overlay(context) && fullScreen(context)

    private fun pkg(context: Context) = Uri.parse("package:${context.packageName}")

    fun overlaySettings(context: Context) = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg(context))

    fun fullScreenSettings(context: Context) =
        if (Build.VERSION.SDK_INT >= 34) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg(context))
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(context))

    fun notificationSettings(context: Context) =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
}
