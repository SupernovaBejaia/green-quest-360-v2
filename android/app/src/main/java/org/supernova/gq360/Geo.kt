package org.supernova.gq360

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.*

// Conventions identiques à la web app (math.js) :
//  monde : x = est, y = "nord" (arbitraire mais fixe), z = haut ;
//  caméra : x = droite de l'image, y = bas, z = direction de visée ;
//  matrices 3x3 ligne par ligne ; Rcw = rotation caméra -> monde.
object Geo {
    const val DEG = PI / 180.0

    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) r[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
        return r
    }

    // monde -> caméra : Rᵀ v
    fun applyT(m: DoubleArray, v: DoubleArray) = doubleArrayOf(
        m[0] * v[0] + m[3] * v[1] + m[6] * v[2],
        m[1] * v[0] + m[4] * v[1] + m[7] * v[2],
        m[2] * v[0] + m[5] * v[1] + m[8] * v[2],
    )

    fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    fun angle(a: DoubleArray, b: DoubleArray) = acos(dot(a, b).coerceIn(-1.0, 1.0))
    fun forward(rcw: DoubleArray) = doubleArrayOf(rcw[2], rcw[5], rcw[8])
    fun yawOf(v: DoubleArray) = atan2(v[0], v[1])
    fun dir(yaw: Double, pitch: Double) = doubleArrayOf(cos(pitch) * sin(yaw), cos(pitch) * cos(yaw), sin(pitch))

    // Appareil (portrait) -> caméra arrière : y et z inversés.
    private val CAM_TO_DEVICE = doubleArrayOf(1.0, 0.0, 0.0, 0.0, -1.0, 0.0, 0.0, 0.0, -1.0)
    fun camToWorld(rDev: DoubleArray) = mul(rDev, CAM_TO_DEVICE)
}

/**
 * Capteur d'orientation partagé, gardé allumé entre la prise de vue et une éventuelle reprise ciblée :
 * les photos refaites sont ainsi mesurées dans le même repère que les premières.
 * TYPE_GAME_ROTATION_VECTOR = gyroscope + accéléromètre, sans boussole (pas de sauts magnétiques).
 */
object OrientationKeeper : SensorEventListener {
    @Volatile var rcw: DoubleArray? = null
        private set
    @Volatile var stamp = 0L
        private set
    var session = 0L
        private set
    private var manager: SensorManager? = null
    private val m = FloatArray(9)

    fun start(ctx: Context): Boolean {
        if (manager != null) return true
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return false
        sm.registerListener(this, sensor, 10_000) // 100 Hz
        manager = sm
        session = System.currentTimeMillis()
        return true
    }

    fun stop() {
        manager?.unregisterListener(this)
        manager = null
        rcw = null
        session = 0L
    }

    val running get() = manager != null

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(m, e.values) // appareil -> monde
        rcw = Geo.camToWorld(DoubleArray(9) { m[it].toDouble() })
        stamp = e.timestamp
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

data class Target(val yaw: Double, val pitch: Double, val ring: Int, val pole: Boolean)

object Targets {
    /**
     * Schéma de prise de vue selon le champ de vision réel de l'objectif (téléphone en portrait).
     * Ultra grand-angle (≈ 90° en largeur) : 8 à l'horizon, 6 vers le haut, 6 vers le bas, ciel, sol = 22.
     * Objectif principal : l'ancien schéma 12 / 8 / 8 / ciel / sol = 30.
     */
    fun make(hfovDeg: Double): List<Target> {
        val t = ArrayList<Target>()
        val d = Geo.DEG
        if (hfovDeg >= 70) {
            for (k in 0 until 8) t += Target(k * 45 * d, 0.0, 0, false)
            for (k in 0 until 6) t += Target((30 + k * 60) * d, 55 * d, 1, false)
            for (k in 0 until 6) t += Target((30 + k * 60) * d, -55 * d, 2, false)
        } else {
            for (k in 0 until 12) t += Target(k * 30 * d, 0.0, 0, false)
            for (k in 0 until 8) t += Target((22.5 + k * 45) * d, 45 * d, 1, false)
            for (k in 0 until 8) t += Target((22.5 + k * 45) * d, -45 * d, 2, false)
        }
        t += Target(0.0, 89.9 * d, 3, true)
        t += Target(0.0, -89.9 * d, 4, true)
        return t
    }
}

object Sharpness {
    /** Rapport détails fins / détails moyens au centre de l'image (une photo bougée perd surtout les détails fins). */
    fun of(gray: FloatArray, w: Int, h: Int): Pair<Double, Double> {
        val s = min(512, min(w, h))
        val x0 = (w - s) / 2; val y0 = (h - s) / 2
        fun lap(img: FloatArray, stride: Int, ox: Int, oy: Int, n: Int): Double {
            var acc = 0.0; var c = 0
            for (y in 1 until n - 1) for (x in 1 until n - 1) {
                val i = (oy + y) * stride + ox + x
                acc += abs(4 * img[i] - img[i - 1] - img[i + 1] - img[i - stride] - img[i + stride]); c++
            }
            return acc / c
        }
        val fine = lap(gray, w, x0, y0, s)
        val hs = s / 2
        val half = FloatArray(hs * hs)
        for (y in 0 until hs) for (x in 0 until hs) {
            val i = (y0 + 2 * y) * w + x0 + 2 * x
            half[y * hs + x] = (gray[i] + gray[i + 1] + gray[i + w] + gray[i + w + 1]) / 4f
        }
        val coarse = lap(half, hs, 0, 0, hs)
        return Pair(if (coarse > 0) fine / coarse else 1.0, coarse)
    }
}
