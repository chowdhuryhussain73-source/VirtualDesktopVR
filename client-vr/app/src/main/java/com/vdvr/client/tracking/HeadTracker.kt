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
 * Gimbal-safe 3-DoF head tracker using Rotation Vector (fallback to Gyroscope).
 * Zero per-frame allocations.
 */
class HeadTracker(context: Context) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotSensor: Sensor? =
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gyroSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val rawRot = FloatArray(16)
    private val camFwd = floatArrayOf(0f, 0f, -1f, 0f)
    private val worldFwd = FloatArray(4)
    private val viewMat = FloatArray(16)

    private var rawYawRad = 0f
    private var baseYawRad = 0f
    private var hasRef = false
    private var lastGyroTs = 0L

    @Volatile
    var yawDeg = 0f
        private set

    @Volatile
    var pitchDeg = 0f
        private set

    init {
        Matrix.setIdentityM(rawRot, 0)
        Matrix.setIdentityM(viewMat, 0)
    }

    fun start() {
        val primary = rotSensor
        if (primary != null) {
            sm.registerListener(this, primary, SensorManager.SENSOR_DELAY_GAME)
        } else if (gyroSensor != null) {
            lastGyroTs = 0L
            sm.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    fun recenter() {
        baseYawRad = rawYawRad
        hasRef = true
        synchronized(this) {
            yawDeg = 0f
            pitchDeg = 0f
            Matrix.setIdentityM(viewMat, 0)
        }
    }

    fun getViewRotationMatrix(out: FloatArray) {
        synchronized(this) {
            System.arraycopy(viewMat, 0, out, 0, 16)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR ||
            event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR
        ) {
            SensorManager.getRotationMatrixFromVector(rawRot, event.values)
            Matrix.multiplyMV(worldFwd, 0, rawRot, 0, camFwd, 0)

            rawYawRad = atan2(worldFwd[0].toDouble(), worldFwd[1].toDouble()).toFloat()
            val elevRad = asin(worldFwd[2].coerceIn(-0.985f, 0.985f).toDouble()).toFloat()

            if (!hasRef) {
                recenter()
                return
            }

            val relYaw = normalizeRad(rawYawRad - baseYawRad)
            val targetYaw = Math.toDegrees(relYaw.toDouble()).toFloat().coerceIn(-170f, 170f)
            val targetPitch = Math.toDegrees(elevRad.toDouble()).toFloat().coerceIn(-75f, 75f)
            val smooth = 0.28f
            val newYaw = yawDeg + (targetYaw - yawDeg) * smooth
            val newPitch = pitchDeg + (targetPitch - pitchDeg) * smooth

            synchronized(this) {
                yawDeg = newYaw
                pitchDeg = newPitch
                Matrix.setIdentityM(viewMat, 0)
                Matrix.rotateM(viewMat, 0, -pitchDeg, 1f, 0f, 0f)
                Matrix.rotateM(viewMat, 0, -yawDeg, 0f, 1f, 0f)
            }
        } else if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (lastGyroTs != 0L) {
                val dt = (event.timestamp - lastGyroTs) * 1e-9f
                val dYaw = Math.toDegrees((event.values[0] * dt).toDouble()).toFloat()
                val dPitch = Math.toDegrees((event.values[1] * dt).toDouble()).toFloat()
                synchronized(this) {
                    yawDeg = (yawDeg + dYaw).coerceIn(-170f, 170f)
                    pitchDeg = (pitchDeg + dPitch).coerceIn(-75f, 75f)
                    Matrix.setIdentityM(viewMat, 0)
                    Matrix.rotateM(viewMat, 0, -pitchDeg, 1f, 0f, 0f)
                    Matrix.rotateM(viewMat, 0, -yawDeg, 0f, 1f, 0f)
                }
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
