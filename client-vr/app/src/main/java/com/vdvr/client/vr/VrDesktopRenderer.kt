package com.vdvr.client.vr

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.vdvr.client.net.CursorState
import com.vdvr.client.settings.ClientPrefs
import com.vdvr.client.settings.LayoutPreset
import com.vdvr.client.tracking.HeadTracker
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/**
 * OpenGL ES 2.0 stereo VR multi-monitor renderer:
 *  - Renders 1 curved monitor (Mirror) or 3 curved monitors side-by-side (-38°, 0°, +38°)
 *    sampling the 3 quadrants of the 2x2 atlas with inset UV cropping (zero bleed borders).
 *  - Supports BOTH GL_TEXTURE_2D (JPEG Atlas immediate mode) AND
 *    GL_TEXTURE_EXTERNAL_OES (zero-copy H.264 MediaCodec SurfaceTexture).
 *  - Renders a crisp floating cursor dot mapped onto whichever monitor holds the PC mouse.
 */
class VrDesktopRenderer(
    private val prefs: ClientPrefs,
    private val headTracker: HeadTracker,
    private val onOesSurfaceReady: (SurfaceTexture) -> Unit
) : GLSurfaceView.Renderer {

    private var tex2dProgram = 0
    private var texOesProgram = 0
    private var solidProgram = 0

    private var tex2dId = 0
    private var texOesId = 0
    private var oesSurfaceTexture: SurfaceTexture? = null

    private var uMvp2d = 0
    private var uUvRect2d = 0
    private var uBright2d = 0
    private var uSharpen2d = 0
    private var aPos2d = 0
    private var aUv2d = 0

    private var uMvpOes = 0
    private var uUvRectOes = 0
    private var uBrightOes = 0
    private var uSharpenOes = 0
    private var aPosOes = 0
    private var aUvOes = 0

    private var uMvpSolid = 0
    private var uColorSolid = 0
    private var aPosSolid = 0

    private val pendingBitmap = AtomicReference<Bitmap?>(null)

    @Volatile
    private var oesFrameAvailable = false

    @Volatile
    var useOesTexture = false

    @Volatile
    var streamMonitors = 1

    @Volatile
    var cursorState = CursorState()

    // Reusable buffers (zero per-frame heap allocation)
    private val projMatrix = FloatArray(16)
    private val viewRot = FloatArray(16)
    private val eyeView = FloatArray(16)
    private val combinedView = FloatArray(16)
    private val model = FloatArray(16)
    private val mv = FloatArray(16)
    private val mvp = FloatArray(16)

    // Pre-built curved monitor quad strip (SEGMENTS + 1 columns x 2 rows)
    private val segments = 20
    private val curvePosBuf: FloatBuffer
    private val curveUvBuf: FloatBuffer
    private val curveVertexCount = (segments + 1) * 2
    private var builtCurvature = -1f

    // Tiny cursor quad
    private val cursorBuf: FloatBuffer = floatBuf(
        floatArrayOf(-0.018f, -0.018f, 0.018f, -0.018f, -0.018f, 0.018f, 0.018f, 0.018f)
    )

    // Subtle dark VR floor horizon grid
    private val floorBuf: FloatBuffer

    private var viewW = 1280
    private var viewH = 720

    init {
        curvePosBuf = ByteBuffer.allocateDirect(curveVertexCount * 3 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        curveUvBuf = ByteBuffer.allocateDirect(curveVertexCount * 2 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        rebuildCurvedMesh(prefs.curvature)

        val lines = ArrayList<Float>()
        for (i in -6..6) {
            val f = i * 1.2f
            lines.add(f); lines.add(-1.6f); lines.add(-7.2f)
            lines.add(f); lines.add(-1.6f); lines.add(7.2f)
            lines.add(-7.2f); lines.add(-1.6f); lines.add(f)
            lines.add(7.2f); lines.add(-1.6f); lines.add(f)
        }
        floorBuf = floatBuf(lines.toFloatArray())
    }

    fun submitBitmap(bmp: Bitmap) {
        val old = pendingBitmap.getAndSet(bmp)
        if (old != null && !old.isRecycled) old.recycle()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.03f, 0.04f, 0.07f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)

        tex2dProgram = buildProgram(VS_QUAD, FS_TEX2D)
        aPos2d = GLES20.glGetAttribLocation(tex2dProgram, "aPos")
        aUv2d = GLES20.glGetAttribLocation(tex2dProgram, "aUv")
        uMvp2d = GLES20.glGetUniformLocation(tex2dProgram, "uMvp")
        uUvRect2d = GLES20.glGetUniformLocation(tex2dProgram, "uUvRect")
        uBright2d = GLES20.glGetUniformLocation(tex2dProgram, "uBrightness")
        uSharpen2d = GLES20.glGetUniformLocation(tex2dProgram, "uSharpen")

        texOesProgram = buildProgram(VS_QUAD, FS_OES)
        aPosOes = GLES20.glGetAttribLocation(texOesProgram, "aPos")
        aUvOes = GLES20.glGetAttribLocation(texOesProgram, "aUv")
        uMvpOes = GLES20.glGetUniformLocation(texOesProgram, "uMvp")
        uUvRectOes = GLES20.glGetUniformLocation(texOesProgram, "uUvRect")
        uBrightOes = GLES20.glGetUniformLocation(texOesProgram, "uBrightness")
        uSharpenOes = GLES20.glGetUniformLocation(texOesProgram, "uSharpen")

        solidProgram = buildProgram(VS_SOLID, FS_SOLID)
        aPosSolid = GLES20.glGetAttribLocation(solidProgram, "aPos")
        uMvpSolid = GLES20.glGetUniformLocation(solidProgram, "uMvp")
        uColorSolid = GLES20.glGetUniformLocation(solidProgram, "uColor")

        val ids = IntArray(2)
        GLES20.glGenTextures(2, ids, 0)
        tex2dId = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex2dId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        texOesId = ids[1]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texOesId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(texOesId).apply {
            setOnFrameAvailableListener { oesFrameAvailable = true }
        }
        oesSurfaceTexture = st
        onOesSurfaceReady(st)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        // Upload newest JPEG frame if available
        pendingBitmap.getAndSet(null)?.let { bmp ->
            if (!bmp.isRecycled) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex2dId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                bmp.recycle()
            }
        }

        // Pull newest zero-copy H.264 MediaCodec frame if available
        if (oesFrameAvailable) {
            oesFrameAvailable = false
            try {
                oesSurfaceTexture?.updateTexImage()
            } catch (_: Throwable) {
            }
        }

        val c = prefs.curvature
        if (kotlin.math.abs(c - builtCurvature) > 0.01f) {
            rebuildCurvedMesh(c)
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        headTracker.getViewRotationMatrix(viewRot)

        if (prefs.stereoEnabled) {
            val halfW = viewW / 2
            val halfIpd = prefs.ipdMeters * 0.5f
            renderEye(0, 0, halfW, viewH, -halfIpd)
            renderEye(halfW, 0, viewW - halfW, viewH, halfIpd)
        } else {
            renderEye(0, 0, viewW, viewH, 0f)
        }
    }

    private fun renderEye(x: Int, y: Int, w: Int, h: Int, eyeOffsetMeters: Float) {
        GLES20.glViewport(x, y, w, h)
        val aspect = w.toFloat() / h.coerceAtLeast(1).toFloat()
        Matrix.perspectiveM(projMatrix, 0, 68f, aspect, 0.1f, 30f)

        Matrix.setIdentityM(eyeView, 0)
        Matrix.translateM(eyeView, 0, -eyeOffsetMeters, 0f, 0f)
        Matrix.multiplyMM(combinedView, 0, eyeView, 0, viewRot, 0)

        // 1. Subtle floor horizon grid
        Matrix.multiplyMM(mvp, 0, projMatrix, 0, combinedView, 0)
        GLES20.glUseProgram(solidProgram)
        GLES20.glLineWidth(1.5f)
        GLES20.glUniformMatrix4fv(uMvpSolid, 1, false, mvp, 0)
        GLES20.glUniform4f(uColorSolid, 0.16f, 0.25f, 0.42f, 0.5f)
        GLES20.glEnableVertexAttribArray(aPosSolid)
        GLES20.glVertexAttribPointer(aPosSolid, 3, GLES20.GL_FLOAT, false, 0, floorBuf)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, floorBuf.capacity() / 3)
        GLES20.glDisableVertexAttribArray(aPosSolid)

        val dist = prefs.screenDistance
        val zoom = prefs.zoomScale
        val preset = prefs.layoutPreset
        val isTripleAtlas = streamMonitors >= 3

        // Small inset prevents texture bleed between 2x2 atlas quadrants
        val eps = 0.002f
        val quadUvs = arrayOf(
            floatArrayOf(eps, eps, 0.5f - eps, 0.5f - eps),           // Monitor 0 (Left)
            floatArrayOf(0.5f + eps, eps, 1.0f - eps, 0.5f - eps),    // Monitor 1 (Center)
            floatArrayOf(eps, 0.5f + eps, 0.5f - eps, 1.0f - eps)     // Monitor 2 (Right)
        )
        val fullUv = floatArrayOf(0f, 0f, 1f, 1f)

        when {
            !isTripleAtlas || preset == LayoutPreset.SINGLE_MIRROR -> {
                val uv = if (isTripleAtlas) quadUvs[1] else fullUv
                drawMonitor(0f, dist, 1.32f * zoom, uv, monIdx = if (isTripleAtlas) 1 else 0)
            }
            preset == LayoutPreset.FOCUS_CENTER -> {
                drawMonitor(-52f, dist + 0.30f, 1.05f * zoom, quadUvs[0], monIdx = 0)
                drawMonitor(0f, dist - 0.25f, 1.48f * zoom, quadUvs[1], monIdx = 1)
                drawMonitor(52f, dist + 0.30f, 1.05f * zoom, quadUvs[2], monIdx = 2)
            }
            else -> {
                // TRIPLE_CURVED: 3 monitors side-by-side in a wide readable wrap-around arc
                drawMonitor(-46f, dist, 1.02f * zoom, quadUvs[0], monIdx = 0)
                drawMonitor(0f, dist, 1.08f * zoom, quadUvs[1], monIdx = 1)
                drawMonitor(46f, dist, 1.02f * zoom, quadUvs[2], monIdx = 2)
            }
        }
    }

    private fun drawMonitor(yawDeg: Float, distance: Float, scale: Float, uvRect: FloatArray, monIdx: Int) {
        val rad = Math.toRadians(yawDeg.toDouble())
        val tx = (sin(rad) * distance).toFloat()
        val tz = (-cos(rad) * distance).toFloat()

        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, tx, 0f, tz)
        Matrix.rotateM(model, 0, -yawDeg, 0f, 1f, 0f)
        Matrix.scaleM(model, 0, scale, scale, 1f)

        Matrix.multiplyMM(mv, 0, combinedView, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projMatrix, 0, mv, 0)

        if (useOesTexture) {
            GLES20.glUseProgram(texOesProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texOesId)
            GLES20.glUniformMatrix4fv(uMvpOes, 1, false, mvp, 0)
            GLES20.glUniform4f(uUvRectOes, uvRect[0], uvRect[1], uvRect[2], uvRect[3])
            GLES20.glUniform1f(uBrightOes, prefs.brightness)
            GLES20.glUniform1f(uSharpenOes, prefs.sharpenAmount)
            GLES20.glEnableVertexAttribArray(aPosOes)
            GLES20.glVertexAttribPointer(aPosOes, 3, GLES20.GL_FLOAT, false, 0, curvePosBuf)
            GLES20.glEnableVertexAttribArray(aUvOes)
            GLES20.glVertexAttribPointer(aUvOes, 2, GLES20.GL_FLOAT, false, 0, curveUvBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, curveVertexCount)
            GLES20.glDisableVertexAttribArray(aPosOes)
            GLES20.glDisableVertexAttribArray(aUvOes)
        } else {
            GLES20.glUseProgram(tex2dProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex2dId)
            GLES20.glUniformMatrix4fv(uMvp2d, 1, false, mvp, 0)
            GLES20.glUniform4f(uUvRect2d, uvRect[0], uvRect[1], uvRect[2], uvRect[3])
            GLES20.glUniform1f(uBright2d, prefs.brightness)
            GLES20.glUniform1f(uSharpen2d, prefs.sharpenAmount)
            GLES20.glEnableVertexAttribArray(aPos2d)
            GLES20.glVertexAttribPointer(aPos2d, 3, GLES20.GL_FLOAT, false, 0, curvePosBuf)
            GLES20.glEnableVertexAttribArray(aUv2d)
            GLES20.glVertexAttribPointer(aUv2d, 2, GLES20.GL_FLOAT, false, 0, curveUvBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, curveVertexCount)
            GLES20.glDisableVertexAttribArray(aPos2d)
            GLES20.glDisableVertexAttribArray(aUv2d)
        }

        // Crisp floating cursor dot mapped onto active monitor
        val cs = cursorState
        if (cs.visible && cs.monitorIdx == monIdx) {
            val halfW = 0.80f
            val halfH = 0.45f
            val cx = (cs.xNorm - 0.5f) * 2f * halfW
            val cy = (0.5f - cs.yNorm) * 2f * halfH
            val cz = (cs.xNorm - 0.5f) * (cs.xNorm - 0.5f) * prefs.curvature * 0.45f + 0.015f

            Matrix.translateM(model, 0, cx, cy, cz)
            Matrix.multiplyMM(mv, 0, combinedView, 0, model, 0)
            Matrix.multiplyMM(mvp, 0, projMatrix, 0, mv, 0)

            GLES20.glUseProgram(solidProgram)
            GLES20.glUniformMatrix4fv(uMvpSolid, 1, false, mvp, 0)
            GLES20.glUniform4f(uColorSolid, 0.0f, 0.90f, 1.0f, 1.0f)
            GLES20.glEnableVertexAttribArray(aPosSolid)
            GLES20.glVertexAttribPointer(aPosSolid, 2, GLES20.GL_FLOAT, false, 0, cursorBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPosSolid)
        }
    }

    private fun rebuildCurvedMesh(curvature: Float) {
        builtCurvature = curvature
        curvePosBuf.clear()
        curveUvBuf.clear()
        val halfW = 0.80f
        val halfH = 0.45f
        for (i in 0..segments) {
            val t = i.toFloat() / segments
            val u = t
            val x = (t - 0.5f) * 2f * halfW
            val z = (t - 0.5f) * (t - 0.5f) * curvature * 0.45f
            // Top vertex
            curvePosBuf.put(x); curvePosBuf.put(halfH); curvePosBuf.put(z)
            curveUvBuf.put(u); curveUvBuf.put(0f)
            // Bottom vertex
            curvePosBuf.put(x); curvePosBuf.put(-halfH); curvePosBuf.put(z)
            curveUvBuf.put(u); curveUvBuf.put(1f)
        }
        curvePosBuf.position(0)
        curveUvBuf.position(0)
    }

    private fun floatBuf(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(data)
            position(0)
        }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compileShader(GLES20.GL_VERTEX_SHADER, vs)
        val f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
        return GLES20.glCreateProgram().also { p ->
            GLES20.glAttachShader(p, v)
            GLES20.glAttachShader(p, f)
            GLES20.glLinkProgram(p)
        }
    }

    private fun compileShader(type: Int, src: String): Int =
        GLES20.glCreateShader(type).also { s ->
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
        }

    companion object {
        private const val VS_QUAD = """
            attribute vec3 aPos;
            attribute vec2 aUv;
            uniform mat4 uMvp;
            uniform vec4 uUvRect;
            varying vec2 vUv;
            void main() {
                gl_Position = uMvp * vec4(aPos, 1.0);
                vUv = vec2(
                    mix(uUvRect.x, uUvRect.z, aUv.x),
                    mix(uUvRect.y, uUvRect.w, aUv.y)
                );
            }
        """

        private const val FS_TEX2D = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform float uBrightness;
            uniform float uSharpen;
            void main() {
                vec2 step = vec2(0.00045, 0.00075);
                vec3 c = texture2D(uTex, vUv).rgb;
                vec3 blur = (
                    texture2D(uTex, vUv + vec2(step.x, 0.0)).rgb +
                    texture2D(uTex, vUv - vec2(step.x, 0.0)).rgb +
                    texture2D(uTex, vUv + vec2(0.0, step.y)).rgb +
                    texture2D(uTex, vUv - vec2(0.0, step.y)).rgb
                ) * 0.25;
                vec3 sharp = c + (c - blur) * (uSharpen * 1.6);
                gl_FragColor = vec4(clamp(sharp * uBrightness, 0.0, 1.0), 1.0);
            }
        """

        private const val FS_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES uTex;
            uniform float uBrightness;
            uniform float uSharpen;
            void main() {
                vec2 step = vec2(0.00045, 0.00075);
                vec3 c = texture2D(uTex, vUv).rgb;
                vec3 blur = (
                    texture2D(uTex, vUv + vec2(step.x, 0.0)).rgb +
                    texture2D(uTex, vUv - vec2(step.x, 0.0)).rgb +
                    texture2D(uTex, vUv + vec2(0.0, step.y)).rgb +
                    texture2D(uTex, vUv - vec2(0.0, step.y)).rgb
                ) * 0.25;
                vec3 sharp = c + (c - blur) * (uSharpen * 1.6);
                gl_FragColor = vec4(clamp(sharp * uBrightness, 0.0, 1.0), 1.0);
            }
        """

        private const val VS_SOLID = """
            attribute vec3 aPos;
            uniform mat4 uMvp;
            void main() {
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val FS_SOLID = """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
        """
    }
}
