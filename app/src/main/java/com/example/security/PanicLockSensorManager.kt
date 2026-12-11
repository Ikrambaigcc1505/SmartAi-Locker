package com.example.security

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt

enum class PanicTriggerReason(val label: String) {
    FACE_DOWN("Face-Down"),
    SHAKE("Firm Shake")
}

/**
 * Pure threshold state machine for detecting Shake and Face-Down panic gestures
 * from 3-axis accelerometer readings (m/s^2) and fused orientation angles (degrees).
 */
class PanicLockDetector(
    private val shakeThresholdG: Float = DEFAULT_SHAKE_THRESHOLD_G,
    private val shakeWindowMs: Long = DEFAULT_SHAKE_WINDOW_MS,
    private val shakeSpikeMinGapMs: Long = DEFAULT_SPIKE_MIN_GAP_MS,
    private val faceDownHoldMs: Long = DEFAULT_FACE_DOWN_HOLD_MS,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    private var seenUprightSinceStart = false
    private var faceDownStartMs = 0L
    private var firstShakeMs = 0L
    private var lastShakeSpikeMs = 0L
    private var shakeCount = 0
    private var lastTriggerMs = Long.MIN_VALUE

    fun reset() {
        seenUprightSinceStart = false
        faceDownStartMs = 0L
        firstShakeMs = 0L
        lastShakeSpikeMs = 0L
        shakeCount = 0
    }

    fun onAccelerometerSample(
        x: Float,
        y: Float,
        z: Float,
        timestampMs: Long
    ): PanicTriggerReason? {
        if (isInCooldown(timestampMs)) {
            return null
        }

        // 1. Face-down detection via gravity/accelerometer Z-axis: require device to have been
        // non-face-down first so unlocking while lying down does not immediately re-lock in a loop.
        val faceDownByAccel = evaluateFaceDownState(
            isUpright = z > UPRIGHT_Z_THRESHOLD,
            isFaceDown = z <= FACE_DOWN_Z_THRESHOLD &&
                abs(x) < MAX_LATERAL_REST_ACCEL &&
                abs(y) < MAX_LATERAL_REST_ACCEL,
            isNeutral = z > FACE_DOWN_Z_THRESHOLD,
            timestampMs = timestampMs
        )
        if (faceDownByAccel != null) {
            return faceDownByAccel
        }

        // 2. Firm shake detection: >= shakeThresholdG twice within shakeWindowMs
        // with a minimum debounce gap so a single sensor burst doesn't double-count.
        val gForce = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        if (gForce >= shakeThresholdG) {
            if (shakeCount == 0 || timestampMs - firstShakeMs > shakeWindowMs) {
                firstShakeMs = timestampMs
                lastShakeSpikeMs = timestampMs
                shakeCount = 1
            } else if (timestampMs - lastShakeSpikeMs >= shakeSpikeMinGapMs) {
                lastShakeSpikeMs = timestampMs
                shakeCount++
                if (shakeCount >= 2) {
                    markTriggered(timestampMs)
                    return PanicTriggerReason.SHAKE
                }
            }
        }

        return null
    }

    /**
     * Evaluates fused device orientation angles (from SensorManager.getOrientation)
     * in degrees: pitch in [-90, 90], roll in [-180, 180].
     * A flat face-down device has |roll| >= 150 deg and |pitch| <= 35 deg.
     */
    fun onOrientationSample(
        pitchDeg: Float,
        rollDeg: Float,
        timestampMs: Long
    ): PanicTriggerReason? {
        if (isInCooldown(timestampMs)) {
            return null
        }

        val absRoll = abs(rollDeg)
        val absPitch = abs(pitchDeg)
        return evaluateFaceDownState(
            isUpright = absRoll < UPRIGHT_MAX_ROLL_DEG,
            isFaceDown = absRoll >= FACE_DOWN_MIN_ROLL_DEG && absPitch <= FACE_DOWN_MAX_PITCH_DEG,
            isNeutral = absRoll < FACE_DOWN_MIN_ROLL_DEG,
            timestampMs = timestampMs
        )
    }

    private fun evaluateFaceDownState(
        isUpright: Boolean,
        isFaceDown: Boolean,
        isNeutral: Boolean,
        timestampMs: Long
    ): PanicTriggerReason? {
        if (isUpright) {
            seenUprightSinceStart = true
            faceDownStartMs = 0L
        } else if (seenUprightSinceStart && isFaceDown) {
            if (faceDownStartMs == 0L) {
                faceDownStartMs = timestampMs
            } else if (timestampMs - faceDownStartMs >= faceDownHoldMs) {
                markTriggered(timestampMs)
                return PanicTriggerReason.FACE_DOWN
            }
        } else if (isNeutral) {
            faceDownStartMs = 0L
        }
        return null
    }

    private fun isInCooldown(timestampMs: Long): Boolean {
        return lastTriggerMs != Long.MIN_VALUE && timestampMs - lastTriggerMs < cooldownMs
    }

    private fun markTriggered(nowMs: Long) {
        lastTriggerMs = nowMs
        reset()
    }

    companion object {
        const val DEFAULT_SHAKE_THRESHOLD_G = 2.45f
        const val DEFAULT_SHAKE_WINDOW_MS = 800L
        const val DEFAULT_SPIKE_MIN_GAP_MS = 120L
        const val DEFAULT_FACE_DOWN_HOLD_MS = 180L
        const val DEFAULT_COOLDOWN_MS = 1_500L

        private const val UPRIGHT_Z_THRESHOLD = -3.5f
        private const val FACE_DOWN_Z_THRESHOLD = -8.3f
        private const val MAX_LATERAL_REST_ACCEL = 5.0f

        private const val UPRIGHT_MAX_ROLL_DEG = 105f
        private const val FACE_DOWN_MIN_ROLL_DEG = 150f
        private const val FACE_DOWN_MAX_PITCH_DEG = 35f
    }
}

/**
 * SensorManager listener wrapper that monitors accelerometer and device orientation
 * (TYPE_ROTATION_VECTOR or TYPE_ACCELEROMETER + TYPE_MAGNETIC_FIELD) to detect
 * Face-Down or Firm Shake panic gestures.
 */
class PanicLockSensorManager(
    context: Context,
    private val onPanicTriggered: (PanicTriggerReason) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val rotationVectorSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val magneticSensor: Sensor? =
        if (rotationVectorSensor == null) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        } else {
            null
        }

    private val detector = PanicLockDetector()
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var lastAccelValues: FloatArray? = null
    private var lastMagnetValues: FloatArray? = null
    private var isRegistered = false

    val hasAccelerometer: Boolean
        get() = accelSensor != null

    val hasOrientationSensor: Boolean
        get() = rotationVectorSensor != null || (accelSensor != null && magneticSensor != null)

    val isMonitoring: Boolean
        get() = isRegistered

    fun start(): Boolean {
        val sm = sensorManager ?: return false
        if (accelSensor == null && rotationVectorSensor == null) return false
        if (isRegistered) return true

        detector.reset()
        lastAccelValues = null
        lastMagnetValues = null

        var anyRegistered = false
        accelSensor?.let { sensor ->
            if (sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)) {
                anyRegistered = true
            }
        }
        rotationVectorSensor?.let { sensor ->
            if (sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)) {
                anyRegistered = true
            }
        }
        magneticSensor?.let { sensor ->
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }

        isRegistered = anyRegistered
        return isRegistered
    }

    fun stop() {
        if (!isRegistered) return
        sensorManager?.unregisterListener(this)
        isRegistered = false
        lastAccelValues = null
        lastMagnetValues = null
        detector.reset()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val sensorType = event?.sensor?.type ?: return
        val values = event.values
        val nowMs = System.currentTimeMillis()

        val trigger: PanicTriggerReason? = when (sensorType) {
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GRAVITY -> {
                if (values.size < 3) return
                lastAccelValues = values.copyOf(3)
                val accelTrigger = detector.onAccelerometerSample(
                    x = values[0],
                    y = values[1],
                    z = values[2],
                    timestampMs = nowMs
                )
                accelTrigger ?: computeFallbackOrientationTrigger(nowMs)
            }

            Sensor.TYPE_ROTATION_VECTOR -> {
                if (values.size < 3) return
                SensorManager.getRotationMatrixFromVector(rotationMatrix, values)
                SensorManager.getOrientation(rotationMatrix, orientationAngles)
                val pitchDeg = Math.toDegrees(orientationAngles[1].toDouble()).toFloat()
                val rollDeg = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()
                detector.onOrientationSample(pitchDeg, rollDeg, nowMs)
            }

            Sensor.TYPE_MAGNETIC_FIELD -> {
                if (values.size < 3) return
                lastMagnetValues = values.copyOf(3)
                computeFallbackOrientationTrigger(nowMs)
            }

            else -> null
        }

        if (trigger != null) {
            onPanicTriggered(trigger)
        }
    }

    private fun computeFallbackOrientationTrigger(nowMs: Long): PanicTriggerReason? {
        if (rotationVectorSensor != null) return null
        val accel = lastAccelValues ?: return null
        val magnet = lastMagnetValues ?: return null
        val ok = SensorManager.getRotationMatrix(rotationMatrix, null, accel, magnet)
        if (!ok) return null
        SensorManager.getOrientation(rotationMatrix, orientationAngles)
        val pitchDeg = Math.toDegrees(orientationAngles[1].toDouble()).toFloat()
        val rollDeg = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()
        return detector.onOrientationSample(pitchDeg, rollDeg, nowMs)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun hasAccelerometer(context: Context): Boolean {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            return sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null ||
                sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) != null ||
                sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null
        }
    }
}
