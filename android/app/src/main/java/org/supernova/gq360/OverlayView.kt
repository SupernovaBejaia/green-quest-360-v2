package org.supernova.gq360

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

/** Dessine les points à viser, le réticule, la progression du maintien et la flèche vers le prochain point. */
class OverlayView(ctx: Context) : View(ctx) {
    var rcw: DoubleArray? = null
    var dirs: List<DoubleArray> = emptyList()
    var targets: List<Target> = emptyList()
    var captured: Set<Int> = emptySet()
    var next = -1
    var holdProgress = -1f // 0..1 pendant le maintien, -1 sinon
    var focalNorm = 0.5     // focale / côté long de l'image
    var showNadir = false

    private val red = Color.rgb(255, 59, 31)
    private val green = Color.rgb(169, 194, 93)
    private val pDone = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green; style = Paint.Style.FILL }
    private val pDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255); style = Paint.Style.FILL }
    private val pNext = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 10f }
    private val pNextFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val pRet = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(230, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 7f }
    private val pHold = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red; style = Paint.Style.STROKE; strokeWidth = 16f; strokeCap = Paint.Cap.ROUND }
    private val pArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL; setShadowLayer(8f, 0f, 0f, Color.BLACK) }

    /** Projection d'une direction du monde sur l'écran. L'aperçu 3:4 remplit la hauteur de l'écran. */
    private fun project(r: DoubleArray, d: DoubleArray): FloatArray? {
        val v = Geo.applyT(r, d)
        if (v[2] <= 0.05) return null
        val f = focalNorm * height // côté long de l'aperçu = hauteur de l'écran
        return floatArrayOf((width / 2 + f * v[0] / v[2]).toFloat(), (height / 2 + f * v[1] / v[2]).toFloat())
    }

    override fun onDraw(c: Canvas) {
        postInvalidateOnAnimation() // redessin continu (animation du point, suivi du téléphone)
        val r = rcw ?: return
        val dp = resources.displayMetrics.density
        val t = System.currentTimeMillis()
        targets.forEachIndexed { i, tg ->
            if (tg.ring == 4 && !showNadir) return@forEachIndexed
            val p = project(r, dirs[i]) ?: return@forEachIndexed
            when {
                i in captured -> c.drawCircle(p[0], p[1], 10 * dp, pDone)
                i == next -> {
                    c.drawCircle(p[0], p[1], (20 + 3 * sin(t / 180.0)).toFloat() * dp, pNext)
                    c.drawCircle(p[0], p[1], 8 * dp, pNextFill)
                }
                else -> c.drawCircle(p[0], p[1], 7 * dp, pDot)
            }
        }
        val cx = width / 2f; val cy = height / 2f; val rad = 34 * dp
        c.drawCircle(cx, cy, rad, pRet)
        if (holdProgress >= 0) c.drawArc(cx - rad, cy - rad, cx + rad, cy + rad, -90f, 360f * holdProgress, false, pHold)
        // Flèche vers le prochain point s'il est loin
        if (next >= 0 && holdProgress < 0) {
            val v = Geo.applyT(r, dirs[next])
            val p = project(r, dirs[next])
            val far = p == null || hypot(p[0] - cx, p[1] - cy) > min(width, height) * 0.32f
            if (far) {
                var ax = v[0]; val ay = v[1]
                if (v[2] < 0 && hypot(ax, ay) < 0.2) ax = 1.0
                val a = atan2(ay, ax).toFloat()
                c.save()
                c.translate(cx + cos(a) * 95 * dp, cy + sin(a) * 95 * dp)
                c.rotate(Math.toDegrees(a.toDouble()).toFloat())
                val path = Path().apply { moveTo(26 * dp, 0f); lineTo(-12 * dp, -18 * dp); lineTo(-5 * dp, 0f); lineTo(-12 * dp, 18 * dp); close() }
                c.drawPath(path, pArrow)
                c.restore()
            }
        }
    }
}
