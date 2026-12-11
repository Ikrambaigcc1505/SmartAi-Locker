package com.example

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import com.example.security.AppLockAccessibilityService
import com.example.security.PanicGestureBroadcastReceiver
import com.example.security.PanicLockDetector
import com.example.security.PanicLockEventBus
import com.example.security.PanicLockSensorManager
import com.example.security.PanicLockSensorService
import com.example.security.PanicTriggerReason
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSensorManager
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PanicLockSensorTest {

    @Test
    fun `detector triggers SHAKE after two high-g spikes within window`() {
        val detector = PanicLockDetector()
        // Baseline upright
        assertNull(detector.onAccelerometerSample(0f, 0f, 9.81f, 1_000L))
        // First ~2.8g spike
        assertNull(detector.onAccelerometerSample(27.5f, 0f, 0f, 1_100L))
        // Too-soon sample within 120ms debounce does not trigger
        assertNull(detector.onAccelerometerSample(27.5f, 0f, 0f, 1_150L))
        // Second >= 2.45g spike >= 120ms later and within 800ms
        val triggered = detector.onAccelerometerSample(0f, 28.0f, 0f, 1_300L)
        assertEquals(PanicTriggerReason.SHAKE, triggered)
    }

    @Test
    fun `detector triggers FACE_DOWN after upright then sustained face down`() {
        val detector = PanicLockDetector()
        // Initial face-down before upright should NOT trigger (prevents relock loop)
        assertNull(detector.onAccelerometerSample(0f, 0f, -9.8f, 1_000L))
        assertNull(detector.onAccelerometerSample(0f, 0f, -9.8f, 1_400L))

        // Upright seen
        assertNull(detector.onAccelerometerSample(0f, 2.0f, 9.5f, 1_600L))
        // Flipped face down — below 180ms hold
        assertNull(detector.onAccelerometerSample(0f, 0f, -9.4f, 1_700L))
        assertNull(detector.onAccelerometerSample(0f, 0f, -9.4f, 1_800L))
        // Held face down >= 180ms
        val triggered = detector.onAccelerometerSample(0.2f, -0.3f, -9.5f, 1_900L)
        assertEquals(PanicTriggerReason.FACE_DOWN, triggered)
    }

    @Test
    fun `detector triggers FACE_DOWN from orientation pitch and roll angles`() {
        val detector = PanicLockDetector()
        // Upright flat (pitch ~ 0, roll ~ 0)
        assertNull(detector.onOrientationSample(pitchDeg = 5f, rollDeg = 8f, timestampMs = 1_000L))
        // Flipped flat face-down (|roll| >= 150 deg, |pitch| <= 35 deg)
        assertNull(detector.onOrientationSample(pitchDeg = 4f, rollDeg = 175f, timestampMs = 1_100L))
        val triggered = detector.onOrientationSample(pitchDeg = -3f, rollDeg = -176f, timestampMs = 1_300L)
        assertEquals(PanicTriggerReason.FACE_DOWN, triggered)
    }

    @Test
    fun `foreground service promotes notification monitors accelerometer clears sessions and broadcasts on SHAKE`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val shadowSm: ShadowSensorManager = Shadows.shadowOf(sensorManager)
        val accelSensor = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
        val rotVectorSensor = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        shadowSm.addSensor(accelSensor)
        shadowSm.addSensor(rotVectorSensor)

        AppLockAccessibilityService.clearUnlockedSessions()
        AppLockAccessibilityService.markPackageTemporarilyUnlocked("com.example.protectedapp")
        assertTrue(AppLockAccessibilityService.isPackageTemporarilyUnlocked("com.example.protectedapp"))

        PanicLockEventBus.setMonitoring(false)
        val controller = Robolectric.buildService(PanicLockSensorService::class.java)
            .create()
            .startCommand(0, 0)
        val service = controller.get()

        // Verify Foreground Service promotion with notification
        val shadowService = Shadows.shadowOf(service)
        assertEquals(PanicLockSensorService.NOTIFICATION_ID, shadowService.lastForegroundNotificationId)
        assertNotNull(shadowService.lastForegroundNotification)

        val sensorWrapper = findPanicSensorWrapper(service)
        assertTrue(sensorWrapper.hasAccelerometer)
        assertTrue(sensorWrapper.hasOrientationSensor)
        assertTrue(sensorWrapper.isMonitoring)
        assertTrue(PanicLockEventBus.isMonitoring.value)
        assertTrue(shadowSm.hasListener(sensorWrapper))

        // Feed two high-g shake events directly via SensorEventListener
        runBlocking {
            val received = mutableListOf<PanicTriggerReason>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(2_000L) {
                    received.add(PanicLockEventBus.events.first())
                }
            }

            sensorWrapper.onSensorChanged(createSensorEvent(accelSensor, 28.0f, 0f, 0f))
            Thread.sleep(150L)
            sensorWrapper.onSensorChanged(createSensorEvent(accelSensor, -28.0f, 0f, 0f))
            collector.join()

            assertEquals(listOf(PanicTriggerReason.SHAKE), received)
        }

        // Session cleared & monitoring stopped
        assertFalse(AppLockAccessibilityService.isPackageTemporarilyUnlocked("com.example.protectedapp"))
        assertFalse(PanicLockEventBus.isMonitoring.value)

        // Verify package-scoped broadcast was emitted
        val appShadow = Shadows.shadowOf(ApplicationProvider.getApplicationContext<SmartAiApplication>())
        val panicBroadcast = appShadow.broadcastIntents.firstOrNull {
            it.action == PanicLockSensorService.ACTION_PANIC_GESTURE_DETECTED
        }
        assertNotNull(panicBroadcast)
        assertEquals(context.packageName, panicBroadcast?.`package`)
        assertEquals(
            PanicTriggerReason.SHAKE.name,
            panicBroadcast?.getStringExtra(PanicLockSensorService.EXTRA_PANIC_REASON)
        )

        // Lock screen Activity launch intent verified
        val nextIntent: Intent = appShadow.nextStartedActivity
        assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
        assertTrue(nextIntent.getBooleanExtra(PanicLockSensorService.EXTRA_PANIC_LOCK_TRIGGERED, false))
        assertEquals(
            PanicTriggerReason.SHAKE.name,
            nextIntent.getStringExtra(PanicLockSensorService.EXTRA_PANIC_REASON)
        )

        controller.destroy()
        assertFalse(sensorWrapper.isMonitoring)
        assertFalse(PanicLockEventBus.isMonitoring.value)
    }

    @Test
    fun `foreground service terminates session wipes temp stream cache and locks immediately on FACE_DOWN`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val shadowSm: ShadowSensorManager = Shadows.shadowOf(sensorManager)
        val accelSensor = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
        shadowSm.addSensor(accelSensor)

        // Create active unlocked app session & decrypted temp stream file
        AppLockAccessibilityService.clearUnlockedSessions()
        AppLockAccessibilityService.markPackageTemporarilyUnlocked("com.example.messenger")
        val tempDir = File(context.cacheDir, "vault_stream").apply { mkdirs() }
        val tempFile = File(tempDir, "secret_preview.mp4").apply { writeText("decrypted-bytes") }
        assertTrue(tempFile.exists())

        PanicLockEventBus.setMonitoring(false)
        val controller = Robolectric.buildService(PanicLockSensorService::class.java)
            .create()
            .startCommand(0, 0)
        val sensorWrapper = findPanicSensorWrapper(controller.get())
        assertTrue(PanicLockEventBus.isMonitoring.value)

        runBlocking {
            val received = mutableListOf<PanicTriggerReason>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(2_000L) {
                    received.add(PanicLockEventBus.events.first())
                }
            }

            // Device held upright, then placed flat face-down for >= 180ms
            sensorWrapper.onSensorChanged(createSensorEvent(accelSensor, 0f, 1.5f, 9.6f))
            sensorWrapper.onSensorChanged(createSensorEvent(accelSensor, 0.1f, -0.1f, -9.5f))
            Thread.sleep(200L)
            sensorWrapper.onSensorChanged(createSensorEvent(accelSensor, 0.0f, 0.1f, -9.6f))
            collector.join()

            assertEquals(listOf(PanicTriggerReason.FACE_DOWN), received)
        }

        // Session & decrypted cache terminated immediately
        assertFalse(AppLockAccessibilityService.isPackageTemporarilyUnlocked("com.example.messenger"))
        assertFalse(tempFile.exists())
        assertFalse(PanicLockEventBus.isMonitoring.value)

        val appShadow = Shadows.shadowOf(ApplicationProvider.getApplicationContext<SmartAiApplication>())
        val nextIntent: Intent = appShadow.nextStartedActivity
        assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
        assertTrue(nextIntent.getBooleanExtra(PanicLockSensorService.EXTRA_PANIC_LOCK_TRIGGERED, false))
        assertEquals(
            PanicTriggerReason.FACE_DOWN.name,
            nextIntent.getStringExtra(PanicLockSensorService.EXTRA_PANIC_REASON)
        )

        controller.destroy()
        assertFalse(PanicLockEventBus.isMonitoring.value)
    }

    @Test
    fun `sensor manager detects FACE_DOWN via rotation vector orientation events`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val shadowSm: ShadowSensorManager = Shadows.shadowOf(sensorManager)
        val rotVectorSensor = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        shadowSm.addSensor(rotVectorSensor)

        val reasons = mutableListOf<PanicTriggerReason>()
        val manager = PanicLockSensorManager(context) { reasons.add(it) }
        assertTrue(manager.hasOrientationSensor)
        assertTrue(manager.start())

        // Identity quaternion (0, 0, 0, 1) -> flat face-up
        manager.onSensorChanged(createSensorEvent(rotVectorSensor, 0f, 0f, 0f))
        // 180-deg rotation around Y-axis -> quaternion (0, 1, 0, 0) -> flat face-down
        manager.onSensorChanged(createSensorEvent(rotVectorSensor, 0f, 1f, 0f))
        Thread.sleep(200L)
        manager.onSensorChanged(createSensorEvent(rotVectorSensor, 0f, 1f, 0f))

        assertEquals(listOf(PanicTriggerReason.FACE_DOWN), reasons)
        manager.stop()
        assertFalse(manager.isMonitoring)
    }

    @Test
    fun `broadcast receiver clears unlocked session and wipes stream cache immediately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppLockAccessibilityService.clearUnlockedSessions()
        AppLockAccessibilityService.markPackageTemporarilyUnlocked("com.example.bankapp")
        val tempDir = File(context.cacheDir, "vault_stream").apply { mkdirs() }
        val tempFile = File(tempDir, "private_doc.pdf").apply { writeText("secret") }
        assertTrue(tempFile.exists())

        var receivedReason: PanicTriggerReason? = null
        val receiver = PanicGestureBroadcastReceiver { reason ->
            receivedReason = reason
        }
        val broadcastIntent = Intent(PanicLockSensorService.ACTION_PANIC_GESTURE_DETECTED).apply {
            setPackage(context.packageName)
            putExtra(PanicLockSensorService.EXTRA_PANIC_REASON, PanicTriggerReason.FACE_DOWN.name)
        }

        receiver.onReceive(context, broadcastIntent)

        assertEquals(PanicTriggerReason.FACE_DOWN, receivedReason)
        assertFalse(AppLockAccessibilityService.isPackageTemporarilyUnlocked("com.example.bankapp"))
        assertFalse(tempFile.exists())
    }

    private fun findPanicSensorWrapper(service: PanicLockSensorService): PanicLockSensorManager {
        val field = PanicLockSensorService::class.java.getDeclaredField("sensorManager")
        field.isAccessible = true
        return field.get(service) as PanicLockSensorManager
    }

    private fun createSensorEvent(sensor: Sensor, x: Float, y: Float, z: Float): SensorEvent {
        val ctor = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
        ctor.isAccessible = true
        val event = ctor.newInstance(3)
        event.sensor = sensor
        event.values[0] = x
        event.values[1] = y
        event.values[2] = z
        return event
    }
}
