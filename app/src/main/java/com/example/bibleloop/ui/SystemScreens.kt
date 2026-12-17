package com.example.bibleloop.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.bibleloop.engine.YOUVERSION_PACKAGE

data class PermissionStatus(
    val notificationAccess: Boolean,
    val postNotifications: Boolean,
    val batteryExempt: Boolean,
) {
    companion object {
        fun read(context: Context): PermissionStatus {
            val access = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            val post = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            val power = context.getSystemService(PowerManager::class.java)
            val battery = power?.isIgnoringBatteryOptimizations(context.packageName) ?: false
            return PermissionStatus(access, post, battery)
        }
    }
}

/** Deep links into system settings, each with a fallback so a button never does nothing. */
object SystemScreens {

    fun openNotificationAccess(context: Context) {
        if (tryStart(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) return
        openAppInfo(context)
    }

    @SuppressLint("BatteryLife")
    fun openBatteryOptimization(context: Context) {
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        if (tryStart(context, request)) return
        if (tryStart(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
        openAppInfo(context)
    }

    fun openAppInfo(context: Context) {
        tryStart(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
        )
    }

    /** Returns false if YouVersion isn't installed. */
    fun openYouVersion(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(YOUVERSION_PACKAGE) ?: return false
        return tryStart(context, launch)
    }

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
