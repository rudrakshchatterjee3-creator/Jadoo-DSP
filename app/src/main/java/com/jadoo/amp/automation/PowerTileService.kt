package com.jadoo.amp.automation

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.jadoo.amp.MainActivity
import com.jadoo.amp.R
import com.jadoo.amp.audio.JadooDspService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings tile for JadOO's master power.
 *
 * Tap: turns the DSP on or off. Long-press: opens the app (MainActivity
 * declares the QS_TILE_PREFERENCES filter for that).
 *
 * While the tile is on screen it binds to the running service and follows
 * the live power state, so changes made in the app show up on the tile too.
 * When the service is not running (after a reboot, or the app never opened
 * since the process died) the tile shows Off, and a tap opens the app. Opening
 * the app starts the service and restores the saved state. Starting the
 * service from a tile tap is not attempted: Android may refuse a background
 * foreground-service start, and the app's own start path already handles
 * onboarding and permissions.
 */
class PowerTileService : TileService() {

    private var scope: CoroutineScope? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as? JadooDspService.LocalBinder)?.getService() ?: return
            scope?.cancel()
            val observer = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            scope = observer
            observer.launch { service.masterEnabled.collect { render(it) } }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            scope?.cancel()
            scope = null
            render(null)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        // flags = 0: bind only if the service is already running. Never creates it.
        bound = bindService(Intent(this, JadooDspService::class.java), connection, 0)
        if (!bound) render(null)
    }

    override fun onStopListening() {
        super.onStopListening()
        scope?.cancel()
        scope = null
        if (bound) {
            try {
                unbindService(connection)
            } catch (_: IllegalArgumentException) {
                // Already unbound by a disconnect; nothing to release.
            }
        }
        bound = false
    }

    override fun onClick() {
        super.onClick()
        val running = JadooDspService.current
        if (running == null) {
            openApp()
        } else {
            running.requestPower(PowerCommand.TOGGLE)
        }
    }

    /** [on] null = the service is not running, shown as Off. */
    private fun render(on: Boolean?) {
        val tile = qsTile ?: return
        val active = on == true
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(if (active) R.string.scr_on else R.string.scr_off)
        }
        tile.updateTile()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
