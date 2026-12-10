package com.jadoo.amp.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import com.jadoo.amp.MainActivity
import com.jadoo.amp.R
import com.jadoo.amp.audio.DpResponse
import com.jadoo.amp.audio.JadooDspService
import com.jadoo.amp.settings.ParametricPreset
import com.jadoo.amp.settings.ParametricPresetPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.ln

/**
 * JadOO's two home-screen widgets.
 *
 *  - Power (2×1): the power button and what it is doing, on which output.
 *  - EQ (4×2): the same, plus the live response curve the engine is writing
 *    (the dashboard's hero curve, read back from the engine) and up to three
 *    saved Parametric presets to switch between.
 *
 * Plain RemoteViews, no extra library. The running service pushes every
 * change here (debounced); when it is not running the widgets show Off and a
 * tap starts it, which Android allows from a widget. Colours follow the
 * wallpaper on Android 12+ and the brand palette before that.
 */
object JadooWidgets {

    /** Everything a widget shows. */
    data class State(
        val running: Boolean,
        val on: Boolean,
        val device: String,
        val curveDb: FloatArray,
        val presets: List<String>,
        val activePreset: String?
    )

    /** Called once by the service: re-renders on every relevant change. */
    @OptIn(FlowPreview::class)
    fun observe(service: JadooDspService, scope: CoroutineScope) {
        scope.launch {
            combine(
                service.masterEnabled,
                service.currentOutputDevice,
                service.responseCurveDb,
                service.parametricPresets,
                service.digitalFilterBandStates
            ) { on, device, curve, presets, _ ->
                State(
                    running = true,
                    on = on,
                    device = shortDevice(device),
                    curveDb = if (on) curve else FloatArray(curve.size),
                    presets = presets.map { it.name },
                    activePreset = service.activeParametricPresetName(presets)
                )
            }.debounce(250).collect { render(service.applicationContext, it) }
        }
    }

    /** Draws [state] into every placed widget of both kinds. */
    fun render(context: Context, state: State) {
        val manager = AppWidgetManager.getInstance(context)
        manager.getAppWidgetIds(ComponentName(context, PowerWidgetProvider::class.java)).forEach { id ->
            manager.updateAppWidget(id, powerViews(context, state))
        }
        val eqIds = manager.getAppWidgetIds(ComponentName(context, EqWidgetProvider::class.java))
        if (eqIds.isNotEmpty()) {
            val curve = curveBitmap(context, state.curveDb, state.on)
            eqIds.forEach { id -> manager.updateAppWidget(id, eqViews(context, state, curve)) }
        }
    }

    /** The state when the service is not running: Off, with the saved presets. */
    suspend fun idleState(context: Context): State {
        val presets = runCatching { ParametricPresetPreferences(context).presets.first() }.getOrDefault(emptyList())
        return State(false, false, "", FloatArray(DpResponse.DISPLAY_FREQUENCIES_HZ.size),
                     presets.map(ParametricPreset::name), null)
    }

    /** Renders from the live service if there is one, else the idle state. */
    fun refresh(context: Context) {
        val service = JadooDspService.current
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            val state = if (service != null) {
                val presets = runCatching { service.parametricPresets.first() }.getOrDefault(emptyList())
                State(true, service.masterEnabled.value, shortDevice(service.currentOutputDevice.value),
                      if (service.masterEnabled.value) service.responseCurveDb.value
                      else FloatArray(DpResponse.DISPLAY_FREQUENCIES_HZ.size),
                      presets.map { it.name }, service.activeParametricPresetName(presets))
            } else idleState(context)
            render(context.applicationContext, state)
        }
    }

    private fun shortDevice(label: String) = label.removePrefix("Bluetooth: ").removePrefix("USB: ")

    private fun subtitle(context: Context, state: State): String {
        val status = context.getString(if (state.on) R.string.scr_on else R.string.scr_off)
        return listOfNotNull(status, state.device.takeIf { it.isNotBlank() }, state.activePreset)
            .joinToString(" · ")
    }

    private fun bindHeader(context: Context, views: RemoteViews, state: State) {
        views.setTextViewText(R.id.widget_subtitle, subtitle(context, state))
        views.setInt(R.id.widget_power, "setBackgroundResource",
                     if (state.on) R.drawable.widget_power_on else R.drawable.widget_power_off)
        views.setInt(R.id.widget_power, "setColorFilter",
                     context.getColor(if (state.on) R.color.widget_on_accent else R.color.widget_on_surface))
        views.setOnClickPendingIntent(R.id.widget_power, serviceIntent(context, JadooDspService.ACTION_TOGGLE_POWER, 10, null))
        views.setOnClickPendingIntent(R.id.widget_open, openApp(context, null, 20))
    }

    private fun powerViews(context: Context, state: State) =
        RemoteViews(context.packageName, R.layout.widget_power).also { bindHeader(context, it, state) }

    private fun eqViews(context: Context, state: State, curve: Bitmap): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_eq)
        bindHeader(context, views, state)
        views.setImageViewBitmap(R.id.widget_curve, curve)
        views.setOnClickPendingIntent(R.id.widget_curve, openApp(context, MainActivity.SCREEN_PEQ, 21))
        val chips = intArrayOf(R.id.widget_preset_0, R.id.widget_preset_1, R.id.widget_preset_2)
        if (state.presets.isEmpty()) {
            // No presets yet: one chip that opens the Parametric EQ to make one.
            views.setViewVisibility(chips[0], View.VISIBLE)
            views.setTextViewText(chips[0], context.getString(R.string.widget_make_preset))
            views.setInt(chips[0], "setBackgroundResource", R.drawable.widget_chip)
            views.setTextColor(chips[0], context.getColor(R.color.widget_on_surface))
            views.setOnClickPendingIntent(chips[0], openApp(context, MainActivity.SCREEN_PEQ, 22))
            views.setViewVisibility(chips[1], View.GONE)
            views.setViewVisibility(chips[2], View.GONE)
        } else {
            chips.forEachIndexed { i, id ->
                val name = state.presets.getOrNull(i)
                if (name == null) { views.setViewVisibility(id, View.GONE); return@forEachIndexed }
                val active = name == state.activePreset
                views.setViewVisibility(id, View.VISIBLE)
                views.setTextViewText(id, name)
                views.setInt(id, "setBackgroundResource", if (active) R.drawable.widget_chip_active else R.drawable.widget_chip)
                views.setTextColor(id, context.getColor(if (active) R.color.widget_on_accent else R.color.widget_on_surface))
                views.setOnClickPendingIntent(id, serviceIntent(context, JadooDspService.ACTION_LOAD_PRESET, 30 + i, name))
            }
        }
        return views
    }

    /** Starts (or reaches) the service with [action]; allowed from a widget tap. */
    private fun serviceIntent(context: Context, action: String, code: Int, preset: String?): PendingIntent {
        val intent = Intent(context, JadooDspService::class.java).setAction(action)
        if (preset != null) intent.putExtra(JadooDspService.EXTRA_PRESET_NAME, preset)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(context, code, intent, flags)
        } else {
            PendingIntent.getService(context, code, intent, flags)
        }
    }

    private fun openApp(context: Context, screen: String?, code: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_SCREEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (screen != null) intent.putExtra(MainActivity.EXTRA_SCREEN, screen)
        return PendingIntent.getActivity(context, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * The response curve as a bitmap, drawn the way the dashboard draws it:
     * log frequency, ±12 dB, a soft fill towards 0 dB and a round-capped line.
     */
    private fun curveBitmap(context: Context, gains: FloatArray, on: Boolean): Bitmap {
        val w = 720; val h = 220
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val accent = context.getColor(if (on) R.color.widget_accent else R.color.widget_on_surface_variant)
        val grid = (context.getColor(R.color.widget_on_surface_variant) and 0x00FFFFFF) or (0x30 shl 24)
        val freqs = DpResponse.DISPLAY_FREQUENCIES_HZ
        val n = minOf(freqs.size, gains.size)
        val pad = 12f
        val range = 12f
        val logLo = ln(20f); val logHi = ln(20_000f)
        fun x(f: Float) = pad + (w - 2 * pad) * (ln(f) - logLo) / (logHi - logLo)
        fun y(db: Float) = h / 2f - (db.coerceIn(-range, range) / range) * (h / 2f - pad)
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = grid; strokeWidth = 2f }
        for (f in floatArrayOf(100f, 1_000f, 10_000f)) c.drawLine(x(f), pad, x(f), h - pad, gridPaint)
        c.drawLine(pad, y(0f), w - pad, y(0f), gridPaint)
        if (n < 2) return bmp
        val xs = FloatArray(n) { x(freqs[it]) }
        val ys = FloatArray(n) { y(gains[it]) }
        val path = Path().apply {
            moveTo(xs[0], ys[0])
            for (i in 0 until n - 1) {
                val i0 = maxOf(i - 1, 0); val i3 = minOf(i + 2, n - 1)
                cubicTo(xs[i] + (xs[i + 1] - xs[i0]) / 6f, ys[i] + (ys[i + 1] - ys[i0]) / 6f,
                        xs[i + 1] - (xs[i3] - xs[i]) / 6f, ys[i + 1] - (ys[i3] - ys[i]) / 6f,
                        xs[i + 1], ys[i + 1])
            }
        }
        val area = Path(path).apply { lineTo(xs[n - 1], y(0f)); lineTo(xs[0], y(0f)); close() }
        val fillTop = (accent and 0x00FFFFFF) or (0x55 shl 24)
        val fillMid = accent and 0x00FFFFFF
        c.drawPath(area, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(fillTop, fillMid, fillTop), null, Shader.TileMode.CLAMP)
        })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent; style = Paint.Style.STROKE; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND
        })
        return bmp
    }
}

/** The 2×1 power widget. */
class PowerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        JadooWidgets.refresh(context)
    }
}

/** The 4×2 curve-and-presets widget. */
class EqWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        JadooWidgets.refresh(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) {
        JadooWidgets.refresh(context)
    }
}
