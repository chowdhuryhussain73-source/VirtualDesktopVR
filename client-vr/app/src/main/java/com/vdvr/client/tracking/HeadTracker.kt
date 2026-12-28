package com.vdvr.client.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Gimbal-safe 3-DoF head tracker fixed for Android ROW-major rotation matrices
 * and phones using virtual/software gyroscopes (e.g., Xiaomi virtual_gyro).
 * Also supports additive manual yaw/pitch offset for touch-drag or D-Pad pan.
 */
class HeadTracker(context: Context) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    // On virtual-gyro phones (no dedicated hardware gyro), TYPE_ROTATION_VECTOR and
    // TYPE_GEOMAGNETIC_ROTATION_VECTOR use acc+mag to give real horizontal left/right yaw.
    private val primarySensor: Sensor? =
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gyroSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val rawRot = FloatArray(16)
    private val viewMat = FloatArray(16)

    private var rawYawRad = 0f
    private var baseYawRad = 0f
    private var rawPitchRad = 0f
    private var basePitchRad = 0f
    private var hasRef = false
    private var lastGyroTs = 0L

    @Volatile
    var manualYawOffsetDeg = 0f

    @Volatile
    var manualPitchOffsetDeg = 0f

    @Volatile
    var yawDeg = 0f
        private set

    @Volatile
    var pitchDeg = 0f
        private set

    @Volatile
    var sensorName: String = primarySensor?.name ?: gyroSensor?.name ?: "None"
        private set

    init {
        Matrix.setIdentityM(rawRot, 0)
        Matrix.setIdentityM(viewMat, 0)
    }

    fun start() {
        val s = primarySensor
        if (s != null) {
            sensorName = s.name
            sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        } else if (gyroSensor != null) {
            sensorName = gyroSensor.name
            lastGyroTs = 0L
            sm.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    fun recenter() {
        baseYawRad = rawYawRad
        basePitchRad = rawPitchRad
        manualYawOffsetDeg = 0f
        manualPitchOffsetDeg = 0f
        hasRef = true
        synchronized(this) {
            yawDeg = 0f
            pitchDeg = 0f
            Matrix.setIdentityM(viewMat, 0)
        }
    }

    fun snapLookToYaw(targetYawDeg: Float) {
        // Compute offset so combined view yaw centers on targetYawDeg
        val sensorOnlyYaw = yawDeg - manualYawOffsetDeg
        manualYawOffsetDeg = (targetYawDeg - sensorOnlyYaw).coerceIn(-120f, 120f)
        manualPitchOffsetDeg = 0f
        rebuildViewMatrix(targetYawDeg, pitchDeg)
    }

    fun addManualPan(dYawDeg: Float, dPitchDeg: Float) {
        manualYawOffsetDeg = (manualYawOffsetDeg + dYawDeg).coerceIn(-120f, 120f)
        manualPitchOffsetDeg = (manualPitchOffsetDeg + dPitchDeg).coerceIn(-45f, 45f)
        rebuildViewMatrix((yawDeg + dYawDeg).coerceIn(-170f, 170f), (pitchDeg + dPitchDeg).coerceIn(-75f, 75f))
    }

    fun getViewRotationMatrix(out: FloatArray) {
        synchronized(this) {
            System.arraycopy(viewMat, 0, out, 0, 16)
        }
    }

    private fun rebuildViewMatrix(yDeg: Float, pDeg: Float) {
        synchronized(this) {
            yawDeg = yDeg
            pitchDeg = pDeg
            Matrix.setIdentityM(viewMat, 0)
            // Positive yaw = looking RIGHT -> world rotates LEFT around +Y
            Matrix.rotateM(viewMat, 0, -pitchDeg, 1f, 0f, 0f)
            Matrix.rotateM(viewMat, 0, yawDeg, 0f, 1f, 0f)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR ||
            event.sensor.type == Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR ||
            event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR
        ) {
            // Android outputs a ROW-major 4x4 matrix R:
            //   row 0 = [rawRot[0], rawRot[1], rawRot[2]]
            //   row 1 = [rawRot[4], rawRot[5], rawRot[6]]
            //   row 2 = [rawRot[8], rawRot[9], rawRot[10]]
            // Rear camera optical axis is local (0, 0, -1), so world forward = -column2(R)
            // = (-rawRot[2], -rawRot[6], -rawRot[10]).
            SensorManager.getRotationMatrixFromVector(rawRot, event.values)
            val wx = -rawRot[2]
            val wy = -rawRot[6]
            val wz = -rawRot[10]

            // Clockwise compass yaw when turning head RIGHT (East from North)
            rawYawRad = atan2(wx.toDouble(), wy.toDouble()).toFloat()
            rawPitchRad = asin(wz.coerceIn(-0.985f, 0.985f).toDouble()).toFloat()

            if (!hasRef) {
                baseYawRad = rawYawRad
                basePitchRad = rawPitchRad
                hasRef = true
                return
            }

            val relYawDeg = Math.toDegrees(normalizeRad(rawYawRad - baseYawRad).toDouble()).toFloat()
            val relPitchDeg = Math.toDegrees((rawPitchRad - basePitchRad).toDouble()).toFloat()

            val targetYaw = (relYawDeg + manualYawOffsetDeg).coerceIn(-170f, 170f)
            val targetPitch = (relPitchDeg + manualPitchOffsetDeg).coerceIn(-75f, 75f)
            val smooth = 0.25f
            val ny = yawDeg + (targetYaw - yawDeg) * smooth
            val np = pitchDeg + (targetPitch - pitchDeg) * smooth
            rebuildViewMatrix(ny, np)
        } else if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (lastGyroTs != 0L) {
                val dt = (event.timestamp - lastGyroTs) * 1e-9f
                // Landscape phone: gyro X rotates yaw left/right, gyro Y tilts up/down
                val dYaw = Math.toDegrees((event.values[0] * dt).toDouble()).toFloat()
                val dPitch = Math.toDegrees((event.values[1] * dt).toDouble()).toFloat()
                val ny = (yawDeg - dYaw).coerceIn(-170f, 170f)
                val np = (pitchDeg + dPitch).coerceIn(-75f, 75f)
                rebuildViewMatrix(ny, np)
            }
            lastGyroTs = event.timestamp
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun normalizeRad(a: Float): Float {
        var r = a
        val pi = Math.PI.toFloat()
        while (r > pi) r -= 2f * pi
        while (r < -pi) r += 2f * pi
        return r
    }
}
