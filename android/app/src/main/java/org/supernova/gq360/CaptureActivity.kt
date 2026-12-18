package org.supernova.gq360

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Rational
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.*

@OptIn(ExperimentalCamera2Interop::class)
class CaptureActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_OPTS = "opts"
        const val EXTRA_RESULT = "result"
        private const val ALIGN_TOL = 4.5 * Geo.DEG
        private const val POLE_TOL = 8.0 * Geo.DEG
        private const val HOLD_MS = 600L
        private const val MAX_SPEED = 7.0 * Geo.DEG   // rad/s
        private const val STILL_SPEED = 2.5 * Geo.DEG // rad/s : immobilité exigée au déclenchement
    }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var countView: TextView
    private lateinit var hintView: TextView
    private lateinit var finishBtn: Button
    private lateinit var flash: View

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private var captureId = "capture"
    private lateinit var dir: File
    private var lang = "fr"
    private var cameraLabel = ""
    private var zoomUsed = 1f
    private var hfovDeg = 90.0
    private var longFovDeg = 106.0
    private var focalNorm = 0.5

    private var targets: List<Target> = emptyList()
    private var dirs: List<DoubleArray> = emptyList()
    private val captured = HashSet<Int>()
    private var retakeTargets: List<Int>? = null
    private var refYaw = Double.NaN
    private val shots = ArrayList<JSONObject>()
    private var pendingSaves = 0

    private var holdTarget = -1
    private var holdStart = 0L
    private var speed = 0.0
    private var lastFwd: DoubleArray? = null
    private var lastStamp = 0L
    private var busy = false
    private var running = false
    private var finishing = false
    private var message: String? = null
    private var messageUntil = 0L
    private val blurTries = HashMap<Int, Int>()
    private val sharpByRing = HashMap<Int, MutableList<Double>>()

    // Exposition : verrouillée à la première photo ; valeurs mémorisées pour les reprises.
    private var locked = false
    @Volatile private var lastExposure: JSONObject? = null
    private var lockedExposure: JSONObject? = null
    private var manualExposure: JSONObject? = null

    private val tone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }.getOrNull() }

    private fun t(key: String): String = (if (lang == "ar") AR else FR)[key] ?: key

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val opts = JSONObject(intent.getStringExtra(EXTRA_OPTS) ?: "{}")
        captureId = opts.optString("captureId", "capture").replace(Regex("[^A-Za-z0-9_-]"), "")
        lang = opts.optString("lang", "fr")
        opts.optJSONObject("retake")?.let { r ->
            val arr = r.getJSONArray("targets")
            retakeTargets = List(arr.length()) { arr.getInt(it) }
            refYaw = r.getDouble("refYaw")
            manualExposure = r.optJSONObject("exposure")
        }
        dir = File(filesDir, "shots/$captureId").apply { mkdirs() }

        buildUi()
        if (!OrientationKeeper.start(this)) {
            AlertDialog.Builder(this).setMessage(t("noMotion")).setPositiveButton("OK") { _, _ -> cancel() }.show()
            return
        }
        startCamera()
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        overlay = OverlayView(this)
        flash = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 90, 24, 40)
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        countView = TextView(this).apply { setTextColor(Color.rgb(227, 223, 194)); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        hintView = TextView(this).apply { setTextColor(Color.WHITE); textSize = 21f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setShadowLayer(8f, 0f, 1f, Color.BLACK) }
        top.addView(countView); top.addView(hintView)
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(32, 32, 32, 80)
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        val cancelBtn = Button(this).apply { text = t("cancel"); setOnClickListener { askCancel() } }
        finishBtn = Button(this).apply {
            text = t("finish"); isEnabled = false
            setBackgroundColor(Color.rgb(232, 16, 12)); setTextColor(Color.WHITE)
            setOnClickListener { finishCapture() }
        }
        bottom.addView(cancelBtn, LinearLayout.LayoutParams(0, 150, 1f).apply { marginEnd = 24 })
        bottom.addView(finishBtn, LinearLayout.LayoutParams(0, 150, 1f))
        val mp = FrameLayout.LayoutParams.MATCH_PARENT
        root.addView(previewView, FrameLayout.LayoutParams(mp, mp))
        root.addView(overlay, FrameLayout.LayoutParams(mp, mp))
        root.addView(flash, FrameLayout.LayoutParams(mp, mp))
        root.addView(top, FrameLayout.LayoutParams(mp, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(bottom, FrameLayout.LayoutParams(mp, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        hintView.text = t("starting")
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = askCancel()
        })
    }

    // ---------- Caméra ----------

    private data class Cand(val info: CameraInfo, val longFov: Double, val shortFov: Double, val zoom: Float, val label: String)

    /** Choisit l'objectif arrière qui voit le plus large (ultra grand-angle 0,6x sur le S24 Ultra). */
    private fun pickCamera(provider: ProcessCameraProvider): Cand? {
        val cands = provider.availableCameraInfos.mapNotNull { info ->
            if (info.lensFacing != CameraSelector.LENS_FACING_BACK) return@mapNotNull null
            val c2 = Camera2CameraInfo.from(info)
            val fl = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return@mapNotNull null
            val size = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@mapNotNull null
            val zMin = (info.zoomState.value?.minZoomRatio ?: 1f).coerceAtMost(1f)
            // Sortie 4:3 : on prend la diagonale du capteur et on en déduit les côtés 4:3.
            val diag = hypot(size.width.toDouble(), size.height.toDouble())
            val longMm = diag * 0.8; val shortMm = diag * 0.6
            val longFov = 2 * atan(longMm / 2 / fl / zMin)
            val shortFov = 2 * atan(shortMm / 2 / fl / zMin)
            Cand(info, longFov, shortFov, zMin, "camera ${c2.cameraId} f=${"%.2f".format(fl)}mm zoom=$zMin")
        }
        cands.forEach { android.util.Log.i("GQ360", "objectif ${it.label} champ ${"%.0f".format(Math.toDegrees(it.longFov))}° x ${"%.0f".format(Math.toDegrees(it.shortFov))}°") }
        return cands.maxByOrNull { it.longFov }.also { android.util.Log.i("GQ360", "choisi : ${it?.label}") }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val cand = pickCamera(provider)
            if (cand == null) { toastAndCancel(t("noCamera")); return@addListener }
            cameraLabel = cand.label
            zoomUsed = cand.zoom
            longFovDeg = Math.toDegrees(cand.longFov)
            hfovDeg = Math.toDegrees(cand.shortFov)
            focalNorm = 0.5 / tan(cand.longFov / 2)

            val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val previewBuilder = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            // On lit en continu l'exposition et la balance des blancs mesurées, pour pouvoir les figer.
            Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: android.hardware.camera2.CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                    val e = JSONObject()
                    res.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { e.put("exposureTime", it) }
                    res.get(CaptureResult.SENSOR_SENSITIVITY)?.let { e.put("iso", it) }
                    res.get(CaptureResult.SENSOR_FRAME_DURATION)?.let { e.put("frameDuration", it) }
                    res.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { g -> e.put("wbGains", JSONArray(listOf(g.red, g.greenEven, g.greenOdd, g.blue))) }
                    res.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { m ->
                        val a = JSONArray(); for (rr in 0..2) for (cc in 0..2) { val v = m.getElement(cc, rr); a.put(v.numerator); a.put(v.denominator) }
                        e.put("ccm", a)
                    }
                    lastExposure = e
                }
            })
            val preview = previewBuilder.build()

            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .setJpegQuality(95)
                .setTargetRotation(Surface.ROTATION_0)
                // 12 Mpx (4000 × 3000) : pleine définition du 0,6x, sans les fichiers géants du capteur 200 Mpx.
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(android.util.Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
            // Correction de la déformation de l'ultra grand-angle, si l'objectif la propose.
            val modes = Camera2CameraInfo.from(cand.info).getCameraCharacteristic(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
            if (modes?.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY) == true)
                Camera2Interop.Extender(captureBuilder).setCaptureRequestOption(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
            val ic = captureBuilder.build()

            try {
                provider.unbindAll()
                val cam = provider.bindToLifecycle(this, cand.info.cameraSelector, preview, ic)
                preview.setSurfaceProvider(previewView.surfaceProvider)
                if (cand.zoom < 1f) cam.cameraControl.setZoomRatio(cand.zoom)
                camera = cam; imageCapture = ic
                manualExposure?.let { applyManualExposure(it) }
            } catch (e: Exception) {
                toastAndCancel(t("noCamera") + "\n" + e.message); return@addListener
            }
            waitForOrientationThenRun()
        }, ContextCompat.getMainExecutor(this))
    }

    /** Fige l'exposition et la balance des blancs (comme un appui long sur l'appareil photo Samsung). */
    private fun lockExposure() {
        val cam = camera ?: return
        lockedExposure = lastExposure
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                .build()
        )
        locked = true
    }

    /** Reprise : on remet exactement l'exposition et la couleur de la prise d'origine (mode manuel). */
    private fun applyManualExposure(e: JSONObject) {
        val cam = camera ?: return
        try {
            val b = CaptureRequestOptions.Builder()
            if (e.has("exposureTime") && e.has("iso")) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, e.getLong("exposureTime"))
                b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, e.getInt("iso"))
                if (e.has("frameDuration")) b.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, e.getLong("frameDuration"))
            }
            if (e.has("wbGains") && e.has("ccm")) {
                val g = e.getJSONArray("wbGains"); val m = e.getJSONArray("ccm")
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                b.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(g.getDouble(0).toFloat(), g.getDouble(1).toFloat(), g.getDouble(2).toFloat(), g.getDouble(3).toFloat()))
                b.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_TRANSFORM, ColorSpaceTransform(Array(9) { Rational(m.getInt(2 * it), m.getInt(2 * it + 1)) }))
            }
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build())
            locked = true
            lockedExposure = e
        } catch (_: Exception) { /* le téléphone refuse le mode manuel : l'exposition sera verrouillée à la première photo */ }
    }

    private fun waitForOrientationThenRun() {
        val r = OrientationKeeper.rcw
        if (r == null) { ui.postDelayed({ waitForOrientationThenRun() }, 50); return }
        if (refYaw.isNaN()) refYaw = Geo.yawOf(Geo.forward(r))
        targets = Targets.make(hfovDeg)
        dirs = targets.map { Geo.dir(refYaw + it.yaw, it.pitch) }
        retakeTargets?.let { rt -> targets.indices.filter { it !in rt }.forEach { captured += it } }
        overlay.targets = targets; overlay.dirs = dirs; overlay.focalNorm = focalNorm
        // Version de test uniquement : appui long = prise forcée du point suivant (tests à distance par câble).
        if (0 != (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)) {
            overlay.setOnLongClickListener {
                val r = OrientationKeeper.rcw
                val i = targets.indices.firstOrNull { it !in captured }
                if (r != null && i != null && !busy) shoot(i, r)
                true
            }
        }
        finishBtn.isEnabled = retakeTargets != null
        running = true
        ui.post(loop)
    }

    // ---------- Logique de prise de vue ----------

    private val loop = object : Runnable {
        override fun run() { if (!running) return; tick(); ui.postDelayed(this, 33) }
    }

    private fun horizonDone() = targets.indices.all { it in captured || targets[it].ring != 0 }
    private fun requiredDone() = targets.indices.all { it in captured || targets[it].ring == 4 }

    private fun nextTarget(fwd: DoubleArray): Int {
        val ringsDone = targets.indices.all { it in captured || targets[it].pole }
        val lastRing = shots.lastOrNull()?.let { targets[it.getInt("target")].ring } ?: 0
        var best = -1; var bd = Double.MAX_VALUE
        targets.forEachIndexed { i, tg ->
            if (i in captured) return@forEachIndexed
            if (tg.pole && !ringsDone) return@forEachIndexed
            if (tg.ring == 4 && !targets.indices.all { it in captured || targets[it].ring == 4 }) return@forEachIndexed
            if (tg.ring != 0 && !horizonDone()) return@forEachIndexed
            val d = Geo.angle(fwd, dirs[i]) + if (tg.ring != lastRing) 12 * Geo.DEG else 0.0
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    private fun tick() {
        val r = OrientationKeeper.rcw ?: return
        val now = System.currentTimeMillis()
        val fwd = Geo.forward(r)
        val stamp = OrientationKeeper.stamp
        lastFwd?.let { lf -> if (stamp > lastStamp) {
            val dt = (stamp - lastStamp) / 1e9
            speed = speed * 0.7 + 0.3 * (Geo.angle(fwd, lf) / dt.coerceAtLeast(0.005))
        } }
        lastFwd = fwd; lastStamp = stamp

        val next = nextTarget(fwd)
        var aimed = -1; var ad = Double.MAX_VALUE
        targets.forEachIndexed { i, tg ->
            if (i in captured) return@forEachIndexed
            val d = Geo.angle(fwd, dirs[i])
            if (d < (if (tg.pole) POLE_TOL else ALIGN_TOL) && d < ad) { ad = d; aimed = i }
        }
        if (aimed >= 0) {
            val tg = targets[aimed]
            if ((tg.ring == 4 && !requiredDone()) || (tg.ring != 0 && !horizonDone())) aimed = -1
        }
        val steady = speed < MAX_SPEED
        if (aimed >= 0 && steady && !busy) {
            if (holdTarget != aimed) { holdTarget = aimed; holdStart = now }
            val held = now - holdStart
            if (held > HOLD_MS && (speed < STILL_SPEED || held > HOLD_MS + 1000)) shoot(aimed, r)
        } else if (aimed < 0 || !steady) holdTarget = -1

        // Roulis : le côté droit de l'image doit rester horizontal (sauf vers le ciel ou le sol)
        val roll = asin(r[6].coerceIn(-1.0, 1.0))
        val tilted = abs(fwd[2]) < 0.94 && abs(roll) > 20 * Geo.DEG

        countView.text = retakeTargets?.let { rt -> t("retakeLeft").replace("{n}", rt.count { it !in captured }.toString()) }
            ?: "${captured.size} / ${targets.size}"
        hintView.text = when {
            message != null && now < messageUntil -> message
            tilted -> t("keepUpright")
            holdTarget >= 0 -> t("hold")
            aimed >= 0 && !steady -> t("moveSlow")
            next >= 0 && targets[next].ring == 4 -> t("nadirHint")
            shots.isEmpty() && retakeTargets == null -> t("firstHint")
            else -> t("aim")
        }
        hintView.setTextColor(if ((message != null && now < messageUntil) || tilted) Color.rgb(255, 181, 71) else Color.WHITE)
        finishBtn.isEnabled = retakeTargets != null || horizonDone()
        finishBtn.alpha = if (finishBtn.isEnabled) 1f else 0.35f
        finishBtn.text = if (retakeTargets == null && requiredDone()) t("finishNow") else t("finish")

        overlay.rcw = r; overlay.next = next; overlay.captured = HashSet(captured)
        overlay.showNadir = requiredDone()
        overlay.holdProgress = if (holdTarget >= 0) ((now - holdStart).toFloat() / HOLD_MS).coerceAtMost(1f) else -1f

        if (requiredDone() && (targets.size - 1) in captured && pendingSaves == 0) finishCapture()
    }

    private fun shoot(i: Int, r: DoubleArray) {
        busy = true; holdTarget = -1
        val rSnap = r.copyOf()
        if (!locked) {
            // Première photo : on fige l'exposition et la couleur pour tout le tour.
            lockExposure()
            ui.postDelayed({ takePhoto(i, rSnap) }, 350)
        } else takePhoto(i, rSnap)
    }

    private fun takePhoto(i: Int, r: DoubleArray) {
        val ic = imageCapture ?: run { busy = false; return }
        val file = File(dir, "shot_${System.currentTimeMillis()}_$i.jpg")
        pendingSaves++
        flash.animate().cancel(); flash.alpha = 0.7f; flash.animate().alpha(0f).setDuration(320).start()
        vibrate(40); tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 80)
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), io, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                val info = analyze(file)
                ui.post { onSaved(i, r, file, info) }
            }
            override fun onError(e: ImageCaptureException) {
                ui.post { pendingSaves--; busy = false; showMessage(t("photoError")) }
            }
        })
    }

    private data class ShotInfo(val w: Int, val h: Int, val sharp: Double, val textured: Boolean)

    /** Dimensions redressées (EXIF) + netteté, sur une version réduite de la photo. */
    private fun analyze(file: File): ShotInfo {
        val exif = ExifInterface(file.absolutePath)
        var w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
        var h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
        val rot = exif.rotationDegrees
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return ShotInfo(w, h, 1.0, false)
        if (w == 0 || h == 0) { w = bmp.width * 2; h = bmp.height * 2 }
        if (rot == 90 || rot == 270) { val tmp = w; w = h; h = tmp }
        val bw = bmp.width; val bh = bmp.height
        val px = IntArray(bw * bh); bmp.getPixels(px, 0, bw, 0, 0, bw, bh); bmp.recycle()
        val g = FloatArray(bw * bh) { val c = px[it]; ((c shr 16 and 255) * 0.299f + (c shr 8 and 255) * 0.587f + (c and 255) * 0.114f) }
        val (ratio, coarse) = Sharpness.of(g, bw, bh)
        return ShotInfo(w, h, ratio, coarse > 2.5)
    }

    private fun onSaved(i: Int, r: DoubleArray, file: File, s: ShotInfo) {
        pendingSaves--
        val ring = targets[i].ring
        val same = sharpByRing[ring].orEmpty()
        val ref = if (same.size >= 3) same.sorted()[same.size / 2] else null
        val blurry = s.textured && (s.sharp < 0.2 || (ref != null && s.sharp < 0.78 * ref))
        val tries = blurTries[i] ?: 0
        if (blurry && tries < 2) {
            // Contrôle qualité immédiat : photo floue refusée, on la refait.
            blurTries[i] = tries + 1
            file.delete()
            showMessage(t("blurRetry")); vibrate(60); ui.postDelayed({ vibrate(60) }, 140)
            busy = false
            return
        }
        if (s.textured && !blurry) sharpByRing.getOrPut(ring) { ArrayList() } += s.sharp
        captured += i
        shots += JSONObject().apply {
            put("file", "$captureId/${file.name}"); put("target", i)
            put("R", JSONArray(r.toList())); put("w", s.w); put("h", s.h)
            put("sharp", (s.sharp * 1000).roundToInt() / 1000.0); put("blurry", blurry); put("t", System.currentTimeMillis())
        }
        busy = false
    }

    private fun finishCapture() {
        if (finishing) return
        if (pendingSaves > 0) { ui.postDelayed({ finishCapture() }, 100); return }
        finishing = true; running = false
        val res = JSONObject().apply {
            put("captureId", captureId)
            put("shots", JSONArray(shots))
            put("targets", JSONArray(targets.map { JSONObject().put("yaw", it.yaw).put("pitch", it.pitch).put("ring", it.ring).put("pole", it.pole) }))
            put("refYaw", refYaw); put("focalNorm", focalNorm)
            put("hfov", hfovDeg); put("longFov", longFovDeg)
            put("camera", JSONObject().put("label", cameraLabel).put("zoom", zoomUsed.toDouble()))
            put("session", OrientationKeeper.session)
            put("retake", retakeTargets != null)
            (lockedExposure ?: lastExposure)?.let { put("exposure", it) }
        }
        setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, res.toString()))
        finish()
    }

    private fun askCancel() {
        if (shots.isEmpty()) { cancel(); return }
        AlertDialog.Builder(this).setMessage(t("confirmCancel"))
            .setPositiveButton(t("yes")) { _, _ -> cancel() }.setNegativeButton(t("no"), null).show()
    }

    private fun cancel() {
        running = false
        if (retakeTargets == null) dir.deleteRecursively() else shots.forEach { File(filesDir, "shots/" + it.getString("file")).delete() }
        setResult(RESULT_CANCELED); finish()
    }

    private fun toastAndCancel(msg: String) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK") { _, _ -> cancel() }.setCancelable(false).show()
    }

    private fun showMessage(m: String) { message = m; messageUntil = System.currentTimeMillis() + 1800 }

    private fun vibrate(ms: Long) {
        runCatching { (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)) }
    }

    override fun onDestroy() {
        running = false
        io.shutdown()
        tone?.release()
        super.onDestroy()
    }

    private val FR = mapOf(
        "starting" to "Préparation de la caméra…",
        "firstHint" to "Visez le point · l'exposition se fige à la 1re photo",
        "aim" to "Visez le point", "hold" to "Ne bougez plus…", "moveSlow" to "Plus lentement",
        "keepUpright" to "Gardez le téléphone droit", "nadirHint" to "Dernière photo (facultative) : visez vos pieds",
        "blurRetry" to "Photo floue, on la refait : ne bougez plus", "photoError" to "Photo ratée, on recommence",
        "retakeLeft" to "Reprise : {n} photo(s) restante(s)",
        "cancel" to "Annuler", "finish" to "Terminer", "finishNow" to "Terminer sans le sol",
        "confirmCancel" to "Abandonner cette photo 360 ?", "yes" to "Oui", "no" to "Non",
        "noCamera" to "Impossible d'ouvrir la caméra.", "noMotion" to "Ce téléphone ne fournit pas l'orientation (gyroscope).",
    )
    private val AR = mapOf(
        "starting" to "تحضير الكاميرا…",
        "firstHint" to "صوّب نحو النقطة · يُثبَّت الضوء عند الصورة الأولى",
        "aim" to "صوّب نحو النقطة", "hold" to "لا تتحرك…", "moveSlow" to "ببطء أكثر",
        "keepUpright" to "أبقِ الهاتف مستقيمًا", "nadirHint" to "الصورة الأخيرة (اختيارية): صوّب نحو قدميك",
        "blurRetry" to "الصورة ضبابية، نعيدها: لا تتحرك", "photoError" to "فشلت الصورة، نعيدها",
        "retakeLeft" to "إعادة: {n} صورة متبقية",
        "cancel" to "إلغاء", "finish" to "إنهاء", "finishNow" to "إنهاء بدون الأرض",
        "confirmCancel" to "التخلي عن صورة 360 هذه؟", "yes" to "نعم", "no" to "لا",
        "noCamera" to "تعذّر فتح الكاميرا.", "noMotion" to "هذا الهاتف لا يوفّر مستشعر الاتجاه.",
    )
}
