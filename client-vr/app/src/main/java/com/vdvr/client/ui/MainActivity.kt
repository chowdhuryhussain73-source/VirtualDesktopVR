package com.vdvr.client.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.vdvr.client.decode.HardwareVideoDecoder
import com.vdvr.client.net.StreamClient
import com.vdvr.client.net.StreamConfig
import com.vdvr.client.net.StreamTelemetry
import com.vdvr.client.settings.ClientPrefs
import com.vdvr.client.tracking.HeadTracker
import com.vdvr.client.vr.VrDesktopRenderer

class MainActivity : Activity() {

    private lateinit var prefs: ClientPrefs
    private lateinit var headTracker: HeadTracker
    private lateinit var renderer: VrDesktopRenderer
    private lateinit var glView: GLSurfaceView
    private lateinit var streamClient: StreamClient
    private val hwDecoder = HardwareVideoDecoder()

    private lateinit var rootFrame: FrameLayout
    private lateinit var connectOverlay: LinearLayout
    private lateinit var hudBar: LinearLayout
    private lateinit var settingsDrawer: LinearLayout
    private lateinit var telemetryTv: TextView
    private lateinit var layoutBtn: TextView
    private lateinit var stereoBtn: TextView

    private var decoderSurface: Surface? = null
    private var isConnected = false
    private var activeConfig = StreamConfig("single", "jpeg", 1920, 1080, 1, 30)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        prefs = ClientPrefs(this)
        headTracker = HeadTracker(this)
        renderer = VrDesktopRenderer(prefs, headTracker) { st ->
            decoderSurface = Surface(st)
        }

        streamClient = StreamClient(
            onConnected = {
                runOnUiThread {
                    isConnected = true
                    connectOverlay.visibility = View.GONE
                    hudBar.visibility = if (prefs.showHud) View.VISIBLE else View.GONE
                    telemetryTv.text = "Connected — waiting for first frame..."
                }
            },
            onDisconnected = { reason ->
                runOnUiThread {
                    isConnected = false
                    hwDecoder.stop()
                    renderer.useOesTexture = false
                    connectOverlay.visibility = View.VISIBLE
                    settingsDrawer.visibility = View.GONE
                    hudBar.visibility = View.GONE
                    toast(reason)
                }
            },
            onConfig = { cfg ->
                activeConfig = cfg
                renderer.streamMonitors = cfg.monitors
                if (cfg.codec == "h264") {
                    val surf = decoderSurface
                    if (surf != null && hwDecoder.start(surf, cfg.atlasW, cfg.atlasH)) {
                        renderer.useOesTexture = true
                    }
                } else {
                    hwDecoder.stop()
                    renderer.useOesTexture = false
                }
            },
            onJpegFrame = { bmp ->
                renderer.useOesTexture = false
                renderer.submitBitmap(bmp)
            },
            onH264Frame = { data, ptsUs, isKey ->
                hwDecoder.feedAccessUnit(data, ptsUs, isKey)
            },
            onCursor = { cursor ->
                renderer.cursorState = cursor
            },
            onTelemetry = { t ->
                runOnUiThread { updateTelemetry(t) }
            }
        )

        buildUi()
        setContentView(rootFrame)
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        headTracker.start()
        hideSystemBars()
    }

    override fun onPause() {
        headTracker.stop()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        streamClient.release()
        hwDecoder.stop()
        decoderSurface?.release()
        super.onDestroy()
    }

    private fun buildUi() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#090C12"))
        }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

            // Smooth finger drag to look left/right/up/down across all 3 monitors,
            // tap to toggle HUD bar!
            var downX = 0f
            var downY = 0f
            var lastX = 0f
            var lastY = 0f
            var dragged = false
            setOnTouchListener { v, ev ->
                if (!isConnected) return@setOnTouchListener false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.x; downY = ev.y
                        lastX = ev.x; lastY = ev.y
                        dragged = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.x - lastX
                        val dy = ev.y - lastY
                        lastX = ev.x; lastY = ev.y
                        if (kotlin.math.abs(ev.x - downX) > 14f || kotlin.math.abs(ev.y - downY) > 14f) {
                            dragged = true
                        }
                        if (dragged) {
                            headTracker.addManualPan(-dx * 0.14f, dy * 0.09f)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) {
                            prefs.showHud = !prefs.showHud
                            hudBar.visibility = if (prefs.showHud) View.VISIBLE else View.GONE
                            if (!prefs.showHud) settingsDrawer.visibility = View.GONE
                            v.performClick()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        rootFrame.addView(glView, matchParent())

        // Connect overlay (shown before streaming starts)
        connectOverlay = buildConnectOverlay()
        rootFrame.addView(
            connectOverlay,
            FrameLayout.LayoutParams(dp(440), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        // Minimal telemetry & control HUD bar
        hudBar = buildHudBar().apply { visibility = View.GONE }
        rootFrame.addView(
            hudBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
            }
        )

        // Settings drawer
        settingsDrawer = buildSettingsDrawer().apply { visibility = View.GONE }
        rootFrame.addView(
            settingsDrawer,
            FrameLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
            }
        )
    }

    private fun buildConnectOverlay(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg("#E0111622", "#3B82F6", 20)
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }

        card.addView(label("Virtual Desktop VR", 20f, true, Color.WHITE))
        card.addView(label("3-Monitor Windows Host Streamer", 12f, false, Color.parseColor("#93C5FD")).apply {
            setPadding(0, dp(2), 0, dp(12))
        })

        val ipEt = inputField("Host IP (USB = 127.0.0.1)", prefs.hostIp)
        val portEt = inputField("Port", prefs.port.toString())
        val pinEt = inputField("Pairing PIN (optional)", prefs.pin)

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        quickRow.addView(chip("USB (127.0.0.1)") { ipEt.setText("127.0.0.1") })
        quickRow.addView(spaceW(8))
        quickRow.addView(chip(if (prefs.stereoEnabled) "Stereo VR: ON" else "Stereo VR: OFF") {
            prefs.stereoEnabled = !prefs.stereoEnabled
            toast(if (prefs.stereoEnabled) "Dual-eye VR enabled" else "Single-screen preview enabled")
        })
        card.addView(quickRow)

        card.addView(label("PC IP Address", 11f, false, Color.parseColor("#94A3B8")))
        card.addView(ipEt)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
        }
        pCol.addView(label("Port", 11f, false, Color.parseColor("#94A3B8")))
        pCol.addView(portEt)
        val pinCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        pinCol.addView(label("PIN (Optional)", 11f, false, Color.parseColor("#94A3B8")))
        pinCol.addView(pinEt)
        row.addView(pCol)
        row.addView(pinCol)
        card.addView(row)

        val connectBtn = Button(this).apply {
            text = "Connect to Windows Desktop"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = panelBg("#2563EB", "#60A5FA", 12)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(12)
            }
            setOnClickListener {
                val ip = ipEt.text?.toString()?.trim().orEmpty().ifEmpty { "127.0.0.1" }
                val port = portEt.text?.toString()?.trim()?.toIntOrNull() ?: 9100
                val pin = pinEt.text?.toString()?.trim().orEmpty()
                prefs.hostIp = ip
                prefs.port = port
                prefs.pin = pin
                streamClient.connect(ip, port, pin)
            }
        }
        card.addView(connectBtn)
        card.addView(label("Tip: Use USB + adb reverse tcp:9100 tcp:9100 for lowest latency.", 10.5f, false, Color.parseColor("#64748B")).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        return card
    }

    private fun buildHudBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = panelBg("#B00E131D", "#33FFFFFF", 16)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        telemetryTv = label("-- FPS  •  -- ms", 11f, true, Color.parseColor("#7DD3FC")).apply {
            setPadding(0, 0, dp(10), 0)
        }
        bar.addView(telemetryTv)

        bar.addView(chip("◀") { headTracker.snapLookToYaw(-46f) })
        bar.addView(spaceW(4))
        bar.addView(chip("●") { headTracker.snapLookToYaw(0f) })
        bar.addView(spaceW(4))
        bar.addView(chip("▶") { headTracker.snapLookToYaw(46f) })
        bar.addView(spaceW(6))

        bar.addView(chip("−") {
            prefs.zoomScale = (prefs.zoomScale - 0.15f).coerceIn(0.75f, 2.35f)
            toast(String.format("Zoom %.2fx", prefs.zoomScale))
        })
        bar.addView(spaceW(4))
        bar.addView(chip("+") {
            prefs.zoomScale = (prefs.zoomScale + 0.15f).coerceIn(0.75f, 2.35f)
            toast(String.format("Zoom %.2fx", prefs.zoomScale))
        })
        bar.addView(spaceW(6))

        layoutBtn = chip(prefs.layoutPreset.label) {
            prefs.layoutPreset = prefs.layoutPreset.next()
            layoutBtn.text = prefs.layoutPreset.label
        }
        bar.addView(layoutBtn)
        bar.addView(spaceW(5))

        stereoBtn = chip(if (prefs.stereoEnabled) "VR" else "2D") {
            prefs.stereoEnabled = !prefs.stereoEnabled
            stereoBtn.text = if (prefs.stereoEnabled) "VR" else "2D"
        }
        bar.addView(stereoBtn)
        bar.addView(spaceW(5))

        bar.addView(chip("Ctr") { headTracker.recenter() })
        bar.addView(spaceW(5))
        bar.addView(chip("Tune") {
            settingsDrawer.visibility = if (settingsDrawer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        bar.addView(spaceW(5))
        bar.addView(chip("×") { streamClient.disconnect() })
        return bar
    }

    private fun buildSettingsDrawer(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg("#DD111622", "#38BDF8", 18)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        card.addView(label("VR Display Tuning", 15f, true, Color.WHITE).apply { setPadding(0, 0, 0, dp(4)) })
        card.addView(label("Sensor: ${headTracker.sensorName}", 10f, false, Color.parseColor("#93C5FD")).apply { setPadding(0, 0, 0, dp(8)) })
        card.addView(slider("Zoom", ((prefs.zoomScale - 0.75f) / 1.60f * 100).toInt()) { p ->
            prefs.zoomScale = 0.75f + (p / 100f) * 1.60f
        })
        card.addView(slider("Distance", ((prefs.screenDistance - 0.95f) / 2.85f * 100).toInt()) { p ->
            prefs.screenDistance = 0.95f + (p / 100f) * 2.85f
        })
        card.addView(slider("Sharpness", (prefs.sharpenAmount * 100).toInt()) { p ->
            prefs.sharpenAmount = p / 100f
        })
        card.addView(slider("IPD", ((prefs.ipdMeters - 0.050f) / 0.028f * 100).toInt()) { p ->
            prefs.ipdMeters = 0.050f + (p / 100f) * 0.028f
        })
        card.addView(slider("Curvature", (prefs.curvature / 0.8f * 100).toInt()) { p ->
            prefs.curvature = (p / 100f) * 0.8f
        })
        card.addView(slider("Brightness", ((prefs.brightness - 0.5f) / 1.1f * 100).toInt()) { p ->
            prefs.brightness = 0.5f + (p / 100f) * 1.1f
        })
        card.addView(chip("Close") { settingsDrawer.visibility = View.GONE }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END
                topMargin = dp(10)
            }
        })
        return card
    }

    private fun updateTelemetry(t: StreamTelemetry) {
        telemetryTv.text = String.format(
            "%.0f FPS • %dms • Y:%+.0f° P:%+.0f°",
            t.fps, t.rttMs, headTracker.yawDeg, headTracker.pitchDeg
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && isConnected) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    headTracker.addManualPan(-12f, 0f)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    headTracker.addManualPan(12f, 0f)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    headTracker.addManualPan(0f, 8f)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    headTracker.addManualPan(0f, -8f)
                    return true
                }
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_X -> {
                    prefs.layoutPreset = prefs.layoutPreset.next()
                    layoutBtn.text = prefs.layoutPreset.label
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_Y -> {
                    prefs.stereoEnabled = !prefs.stereoEnabled
                    stereoBtn.text = if (prefs.stereoEnabled) "VR" else "2D"
                    return true
                }
                KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_BUTTON_START -> {
                    headTracker.recenter()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    prefs.zoomScale = (prefs.zoomScale + 0.15f).coerceIn(0.75f, 2.35f)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    prefs.zoomScale = (prefs.zoomScale - 0.15f).coerceIn(0.75f, 2.35f)
                    return true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B -> {
                    if (settingsDrawer.visibility == View.VISIBLE) {
                        settingsDrawer.visibility = View.GONE
                    } else {
                        prefs.showHud = !prefs.showHud
                        hudBar.visibility = if (prefs.showHud) View.VISIBLE else View.GONE
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    private fun slider(name: String, initial: Int, onChange: (Int) -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
            addView(label(name, 12f, false, Color.parseColor("#CBD5E1")).apply {
                layoutParams = LinearLayout.LayoutParams(dp(82), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(SeekBar(this@MainActivity).apply {
                max = 100
                progress = initial.coerceIn(0, 100)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) onChange(p)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            })
        }
    }

    private fun inputField(hintText: String, initial: String): EditText = EditText(this).apply {
        hint = hintText
        setText(initial)
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setSingleLine(true)
        background = panelBg("#1A2232", "#334155", 10)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(3)
            bottomMargin = dp(8)
        }
    }

    private fun chip(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        isClickable = true
        isFocusable = true
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = panelBg("#263248", "#55FFFFFF", 10)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        setOnClickListener { onClick() }
    }

    private fun label(txt: String, sp: Float, bold: Boolean, color: Int): TextView = TextView(this).apply {
        text = txt
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun panelBg(fillHex: String, strokeHex: String, radiusDp: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
    }

    private fun spaceW(dpVal: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1)
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()
}
