package com.surge.dm

import com.surge.dm.engine.Updates
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import android.view.animation.AccelerateInterpolator
import android.widget.Toast
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Shutdown
import com.surge.dm.data.Prefs
import com.surge.dm.ui.ShutdownCountdown
import androidx.compose.runtime.collectAsState
import com.surge.dm.ui.CrashDialog
import com.surge.dm.util.CrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.surge.dm.ui.AddMode
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.SurgeApp
import com.surge.dm.ui.theme.SurgeTheme
import com.surge.dm.util.sharedLink

class MainActivity : ComponentActivity() {
    private var pending by mutableStateOf<AddRequest?>(null, referentialEqualityPolicy())
    private var openId by mutableStateOf<Long?>(null)
    private var crash by mutableStateOf<CrashLog.Report?>(null)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // The app is drawn underneath straight away. The splash stays only until its icon animation has
        // played to the end (the platform stamps the start with the wall clock), then it is gone at once.
        splash.setOnExitAnimationListener { provider ->
            val start = provider.iconAnimationStartMillis
            val left = if (start > 0) start + provider.iconAnimationDurationMillis - System.currentTimeMillis() else 0
            provider.view.animate().alpha(0f).setStartDelay(left.coerceIn(0, 700)).setDuration(120)
                .setInterpolator(AccelerateInterpolator()).withEndAction { provider.remove() }.start()
        }
        if (savedInstanceState == null) handleIntent(intent)

        // The power button (or the schedule) shut Surge down: close, and the process ends once this is gone.
        Shutdown.onScreenCreated()
        lifecycleScope.launch { Shutdown.closing.collect { if (it) finishAndRemoveTask() } }
        // Android wants to ask the user about the update of Surge.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Updates.question.collect { window ->
                    window ?: return@collect
                    Updates.asked()
                    if (runCatching { startActivity(window) }.isFailure) Updates.failed(false)
                }
            }
        }
        // Downloads kept at the last shutdown continue now that Surge is open again, unless a start time is set.
        if (savedInstanceState == null && !Prefs.scheduleStart.value) DownloadEngine.resumeHeld()

        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT == 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())

        // Did Surge crash or freeze last time? Say so once, with a report that can be shared.
        if (savedInstanceState == null) lifecycleScope.launch {
            crash = withContext(Dispatchers.IO) { runCatching { CrashLog.pending(this@MainActivity) }.getOrNull() }
        }

        setContent {
            SurgeTheme {
                SurgeApp(pending = pending, openId = openId, onConsumed = { pending = null; openId = null })
                crash?.let { report -> CrashDialog(report, onDismiss = { CrashLog.markSeen(report); crash = null }) }
                val countdown by Shutdown.countdown.collectAsState()
                countdown?.let { reason ->
                    ShutdownCountdown(
                        reason,
                        onKeepOpen = Shutdown::cancelCountdown,
                        onShutDown = { Shutdown.confirmCountdown(this@MainActivity) },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Shutdown.onScreenShown()
        Updates.onShown()
        // Back in front: if downloads are waiting but the service didn't start in the background, start it now.
        DownloadEngine.ensureService()
    }

    /** Every way of opening another app or a picker from Surge's screens goes through here. */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        Shutdown.onOpenedSomething()
    }

    override fun onStop() {
        Shutdown.onScreenHidden(this)
        super.onStop()
    }

    override fun onDestroy() {
        Shutdown.onScreenDestroyed(isFinishing)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // Opened again from the list of recent apps: that comes with the link of back then.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        intent.getLongExtra(EXTRA_OPEN_ID, -1L).takeIf { it > 0 }?.let { openId = it; return }
        pending = when (intent.action) {
            Intent.ACTION_SEND -> sharedLink(intent)?.let { AddRequest(url = it) }
                ?: null.also { Toast.makeText(this, "There's no link in what was shared", Toast.LENGTH_LONG).show() }
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                when (data.scheme) {
                    "magnet" -> AddRequest(url = data.toString(), mode = AddMode.TORRENT)
                    "content", "file" -> AddRequest(torrentUri = data, mode = AddMode.TORRENT)
                    "http", "https" -> if (data.path?.endsWith(".torrent", true) == true)
                        AddRequest(url = data.toString(), mode = AddMode.TORRENT)
                    else AddRequest(url = data.toString(), mime = intent.type)
                    else -> null
                }
            }
            else -> null
        }
    }

    companion object {
        const val EXTRA_OPEN_ID = "open_id"
    }
}
