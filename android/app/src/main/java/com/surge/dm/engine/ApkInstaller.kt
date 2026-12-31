package com.surge.dm.engine

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.IntentCompat
import java.io.File

/**
 * Gives a new version of Surge to Android's installer. From Android 12 on that needs no further question, because Surge
 * only updates itself; before, and whenever Android thinks better of it, it asks the user in a window of its own.
 */
internal object ApkInstaller {
    fun allowed(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** Android's page with the switch for it. */
    fun permission(ctx: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", ctx.packageName, null))

    fun start(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        // Left over from a try that came to nothing.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName) // anything else is refused
        params.setSize(apk.length())
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("Surge.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                    session.fsync(out)
                }
                // Android fills in how it went, so it must be able to change this one.
                val changeable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val answer = Intent(ctx, InstallReceiver::class.java).setPackage(ctx.packageName)
                session.commit(PendingIntent.getBroadcast(ctx, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or changeable).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }
}

/** What Android says about the update. Not exported: only the installer's answer reaches it. (After a success, Surge is a new one already.) */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let(Updates::ask) ?: Updates.failed(false)
            return
        }
        Log.w("Surge", "The update wasn't installed ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        Updates.failed(damaged = status == PackageInstaller.STATUS_FAILURE_INVALID)
        val why = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> return // the user said no
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough space for the update"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android didn't allow the update"
            else -> "The update couldn't be installed. You can also get it from Surge's page on GitHub."
        }
        Toast.makeText(ctx, why, Toast.LENGTH_LONG).show()
    }
}
