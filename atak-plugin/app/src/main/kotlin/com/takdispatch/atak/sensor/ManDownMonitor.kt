package com.takdispatch.atak.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Man Down immobility detector (v2.0):
 * Monitors accelerometer; if enabled and motionless for [immobilityTimeoutMs],
 * invokes [onImmobilityDetected] to display a 15s cancellation countdown before auto-SOS.
 */
class ManDownMonitor(
    context: Context,
    private val immobilityTimeoutMs: Long = 60_000L,
    private val onImmobilityDetected: () -> Unit
) : SensorEventListener {

    companion object {
        private const val MOVEMENT_DELTA_THRESHOLD = 0.65f
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    var isEnabled: Boolean = false
        private set

    private var lastMotionMs: Long = System.currentTimeMillis()
    private var lastMagnitude: Float = 9.81f
    private var alertFired: Boolean = false

    private val watchdog = object : Runnable {
        override fun run() {
            if (!isEnabled) return
            val stillFor = System.currentTimeMillis() - lastMotionMs
            if (stillFor >= immobilityTimeoutMs && !alertFired) {
                alertFired = true
                onImmobilityDetected()
            }
            handler.postDelayed(this, 2_000L)
        }
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (isEnabled == enabled) return isEnabled
        isEnabled = enabled
        if (enabled) {
            lastMotionMs = System.currentTimeMillis()
            alertFired = false
            accelSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
            handler.removeCallbacks(watchdog)
            handler.postDelayed(watchdog, 2_000L)
        } else {
            stop()
        }
        return isEnabled
    }

    fun resetAlert() {
        lastMotionMs = System.currentTimeMillis()
        alertFired = false
    }

    fun stop() {
        isEnabled = false
        handler.removeCallbacks(watchdog)
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val mag = sqrt(x * x + y * y + z * z)
        if (abs(mag - lastMagnitude) >= MOVEMENT_DELTA_THRESHOLD) {
            lastMotionMs = System.currentTimeMillis()
            alertFired = false
        }
        lastMagnitude = mag
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
