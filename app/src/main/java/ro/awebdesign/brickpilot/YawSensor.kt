package ro.awebdesign.brickpilot

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/**
 * Cât s-a rotit robotul în jurul verticalei, din giroscopul telefonului. Verticala vine din senzorul de
 * gravitație, deci merge oricum ar fi prins telefonul pe robot. Unghi în grade, stânga = pozitiv.
 */
class YawSensor(context: Context) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravity: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val available get() = gyro != null && gravity != null

    /** Unghiul integrat, grade (stânga = pozitiv). NaN cât timp nu a pornit. */
    @Volatile var yawDeg = Float.NaN
        private set

    /** Viteza de rotire, grade pe secundă (stânga = pozitiv). */
    @Volatile var rateDegS = 0f
        private set

    // Direcția „în sus”, în coordonatele telefonului
    private val up = floatArrayOf(0f, 1f, 0f)
    private var hasUp = false
    private var lastNs = 0L

    fun start() {
        if (!available) return
        yawDeg = 0f
        lastNs = 0L
        // SENSOR_DELAY_FASTEST cere pe Android 12+ permisiunea HIGH_SAMPLING_RATE_SENSORS și oprea aplicația la
        // pornire; GAME e destul. O problemă cu senzorii nu trebuie să oprească aplicația: merge și fără giroscop
        try {
            sm.registerListener(this, gravity, SensorManager.SENSOR_DELAY_GAME)
            sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        } catch (e: RuntimeException) {
            sm.unregisterListener(this)
            yawDeg = Float.NaN
        }
    }

    fun stop() {
        sm.unregisterListener(this)
        yawDeg = Float.NaN
        rateDegS = 0f
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                val n = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                if (n < 1f) return
                // Accelerometrul are zgomot de la mers: îl netezim; gravitația vine deja curată
                val k = if (e.sensor.type == Sensor.TYPE_GRAVITY || !hasUp) 1f else 0.05f
                for (i in 0..2) up[i] += k * (e.values[i] / n - up[i])
                hasUp = true
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!hasUp) return
                // Rotirea în jurul verticalei: proiecția vitezei unghiulare pe „sus” (regula mâinii drepte:
                // pozitiv = spre stânga, văzut de sus)
                val rad = e.values[0] * up[0] + e.values[1] * up[1] + e.values[2] * up[2]
                val deg = Math.toDegrees(rad.toDouble()).toFloat()
                rateDegS = deg
                if (lastNs != 0L) {
                    val dt = ((e.timestamp - lastNs) / 1e9f).coerceIn(0f, 0.05f)
                    yawDeg += deg * dt
                }
                lastNs = e.timestamp
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
