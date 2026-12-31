package com.surge.dm.util

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** Battery optimization: with it on, Android may pause downloads with the screen off and stop the app overnight. */
object Battery {
    fun isExempt(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }.getOrDefault(true)

    /** The user set battery use to "Restricted" in App info: background work is stopped whatever Surge does. */
    fun isRestricted(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 28 && runCatching {
        ctx.getSystemService(ActivityManager::class.java).isBackgroundRestricted
    }.getOrDefault(false)

    /** Asks Android to leave Surge out of battery optimization, or opens the screen where that is changed. */
    @SuppressLint("BatteryLife")
    fun request(ctx: Context) {
        val pkg = Uri.parse("package:${ctx.packageName}")
        val tries = buildList {
            if (isRestricted(ctx)) add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
            if (!isExempt(ctx)) add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
        for (intent in tries) {
            try {
                ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
    }
}
