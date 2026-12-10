package com.jadoo.amp.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.jadoo.amp.audio.JadooDspService

/**
 * Receives power commands from Tasker (or any app that sends the broadcast).
 *
 * Exported on purpose: Tasker is a separate app and cannot hold a
 * signature permission. The only thing a command can do is switch the
 * master power on, off or flip it. Nothing is read back out.
 *
 * If the service is already running in this process the command goes straight
 * to it. Otherwise the service is started with the command, and it applies the
 * command once the saved session has been restored (see requestPower).
 */
class PowerBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PowerCommand.ACTION_POWER) return

        val raw = intent.getStringExtra(PowerCommand.EXTRA_STATE)
        val command = PowerCommand.parse(raw)
        if (command == null) {
            Log.w(TAG, "Ignored power command, unknown state '$raw' (use on, off or toggle)")
            return
        }

        val running = JadooDspService.current
        if (running != null) {
            running.requestPower(command)
            return
        }

        val serviceIntent = Intent(context, JadooDspService::class.java).apply {
            action = PowerCommand.ACTION_POWER
            putExtra(PowerCommand.EXTRA_STATE, command.wireName)
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            // Android 12+ can refuse a foreground start from the background.
            // The command is dropped; open JadOO once to start the service.
            Log.w(TAG, "Could not start DSP service for power command: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "PowerBroadcastReceiver"
    }
}
