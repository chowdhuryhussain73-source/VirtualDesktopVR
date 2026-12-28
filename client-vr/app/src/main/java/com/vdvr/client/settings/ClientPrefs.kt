package com.vdvr.client.settings

import android.content.Context
import android.content.SharedPreferences

enum class LayoutPreset(val label: String) {
    TRIPLE_CURVED("Triple"),
    FOCUS_CENTER("Focus Zoom"),
    SINGLE_MIRROR("Single");

    fun next(): LayoutPreset = values()[(ordinal + 1) % values().size]
}

class ClientPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("vdvr_client_prefs", Context.MODE_PRIVATE)

    var hostIp: String
        get() = prefs.getString("host_ip", "127.0.0.1") ?: "127.0.0.1"
        set(v) = prefs.edit().putString("host_ip", v.trim()).apply()

    var port: Int
        get() = prefs.getInt("port", 9100).coerceIn(1024, 65535)
        set(v) = prefs.edit().putInt("port", v.coerceIn(1024, 65535)).apply()

    var pin: String
        get() = prefs.getString("pin", "") ?: ""
        set(v) = prefs.edit().putString("pin", v.trim()).apply()

    var stereoEnabled: Boolean
        get() = prefs.getBoolean("stereo_enabled", true)
        set(v) = prefs.edit().putBoolean("stereo_enabled", v).apply()

    var layoutPreset: LayoutPreset
        get() = LayoutPreset.values().getOrElse(prefs.getInt("layout_preset", 0)) { LayoutPreset.TRIPLE_CURVED }
        set(v) = prefs.edit().putInt("layout_preset", v.ordinal).apply()

    var ipdMeters: Float
        get() = prefs.getFloat("ipd_meters", 0.064f).coerceIn(0.050f, 0.078f)
        set(v) = prefs.edit().putFloat("ipd_meters", v.coerceIn(0.050f, 0.078f)).apply()

    // Closer default distance (1.55m) + zoom scale (1.30x) so text & buttons are readable!
    var screenDistance: Float
        get() = prefs.getFloat("screen_distance", 1.55f).coerceIn(0.95f, 3.8f)
        set(v) = prefs.edit().putFloat("screen_distance", v.coerceIn(0.95f, 3.8f)).apply()

    var zoomScale: Float
        get() = prefs.getFloat("zoom_scale", 1.30f).coerceIn(0.75f, 2.35f)
        set(v) = prefs.edit().putFloat("zoom_scale", v.coerceIn(0.75f, 2.35f)).apply()

    var brightness: Float
        get() = prefs.getFloat("brightness", 1.08f).coerceIn(0.5f, 1.6f)
        set(v) = prefs.edit().putFloat("brightness", v.coerceIn(0.5f, 1.6f)).apply()

    var sharpenAmount: Float
        get() = prefs.getFloat("sharpen_amount", 0.45f).coerceIn(0.0f, 1.0f)
        set(v) = prefs.edit().putFloat("sharpen_amount", v.coerceIn(0.0f, 1.0f)).apply()

    var curvature: Float
        get() = prefs.getFloat("curvature", 0.30f).coerceIn(0.0f, 0.8f)
        set(v) = prefs.edit().putFloat("curvature", v.coerceIn(0.0f, 0.8f)).apply()

    var showHud: Boolean
        get() = prefs.getBoolean("show_hud", true)
        set(v) = prefs.edit().putBoolean("show_hud", v).apply()
}
