package com.cazaautos.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var statusChip: TextView
    private lateinit var countChip: TextView

    private lateinit var cameraExecutor: ExecutorService
    private var detector: CarDetector? = null
    @Volatile private var detectorError: String? = null
    private val tracker = Tracker()
    private lateinit var gemini: GeminiClient

    private var frames = 0
    private var fpsWindowStart = 0L
    @Volatile private var fps = 0f
    @Volatile private var identified = 0
    private val totalValue = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var rareCount = 0
    private val money = java.text.NumberFormat.getCurrencyInstance(java.util.Locale.forLanguageTag("es-MX"))
        .apply { maximumFractionDigits = 0 }

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else statusChip.text = "Necesito permiso de cámara"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashReporter()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        gemini = GeminiClient(getSharedPreferences("ajustes", Context.MODE_PRIVATE))
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildUi()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
        if (!showLastCrash() && gemini.apiKey.isEmpty()) showSettings(firstTime = true)
    }

    // ---------- Reporte de errores ----------

    /** Si la app se cierra por un error, lo guarda para mostrarlo la próxima vez. */
    private fun installCrashReporter() {
        val prefs = getSharedPreferences("errores", Context.MODE_PRIVATE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                prefs.edit().putString("ultimo", "Hilo: ${thread.name}\n" + Log.getStackTraceString(e).take(3000)).commit()
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, e)
        }
    }

    private fun showLastCrash(): Boolean {
        val prefs = getSharedPreferences("errores", Context.MODE_PRIVATE)
        val text = prefs.getString("ultimo", null) ?: return false
        prefs.edit().remove("ultimo").apply()
        val tv = TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle("La app se cerró por este error")
            .setMessage("Mándale una captura de esto a Claude para que lo corrija.")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("OK") { _, _ -> if (gemini.apiKey.isEmpty()) showSettings(firstTime = true) }
            .show()
        return true
    }

    private fun showError(msg: String) = runOnUiThread { statusChip.text = msg }

    /** Contador de abajo: autos vistos, valor total y cuántos raros. */
    private fun updateCounter() {
        countChip.text = if (identified == 0) {
            "Apunta a la calle"
        } else {
            val autos = if (identified == 1) "1 auto" else "$identified autos"
            val raros = when (rareCount) { 0 -> ""; 1 -> " · ⭐ 1 raro"; else -> " · ⭐ $rareCount raros" }
            "$autos · ${money.format(totalValue.get())}$raros"
        }
    }

    // ---------- Interfaz ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun chip(): TextView = TextView(this).apply {
        setTextColor(Color.WHITE)
        textSize = 13f
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat(); setColor(Color.argb(170, 0, 0, 0))
        }
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
        overlay = OverlayView(this)
        statusChip = chip().apply { text = "Iniciando cámara…" }
        countChip = chip().apply {
            text = "Apunta a la calle"
            textSize = 15f
            // Mantener presionado: reiniciar el contador
            setOnLongClickListener {
                identified = 0; rareCount = 0; totalValue.set(0)
                updateCounter()
                Toast.makeText(this@MainActivity, "Contador en cero", Toast.LENGTH_SHORT).show()
                true
            }
        }
        val gear = TextView(this).apply {
            text = "⚙"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.argb(170, 0, 0, 0))
            }
            contentDescription = "Ajustes"
            setOnClickListener { showSettings(firstTime = false) }
        }

        val topBar = FrameLayout(this)
        topBar.addView(statusChip, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        topBar.addView(gear, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL))

        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(countChip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            (topBar.layoutParams as FrameLayout.LayoutParams).setMargins(bars.left + dp(12), bars.top + dp(10), bars.right + dp(12), 0)
            (countChip.layoutParams as FrameLayout.LayoutParams).setMargins(0, 0, 0, bars.bottom + dp(18))
            topBar.requestLayout(); countChip.requestLayout()
            insets
        }
    }

    private fun showSettings(firstTime: Boolean) {
        val prefs = getSharedPreferences("ajustes", Context.MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
        }
        val help = TextView(this).apply {
            text = "La app usa Gemini de Google para reconocer cada auto. Saca tu clave gratis en Google AI Studio " +
                "(botón de abajo), cópiala y pégala aquí."
            textSize = 14f
        }
        val getKey = Button(this).apply {
            text = "Obtener clave gratis"
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
            }
        }
        val key = EditText(this).apply {
            hint = "Pega tu clave de API aquí"
            setText(prefs.getString(GeminiClient.KEY_API, ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
        }
        val model = EditText(this).apply {
            hint = "Modelo"
            setText(prefs.getString(GeminiClient.KEY_MODEL, GeminiClient.DEFAULT_MODEL))
            isSingleLine = true
        }
        val rpm = EditText(this).apply {
            hint = "Autos por minuto (máx.)"
            setText(prefs.getInt(GeminiClient.KEY_RPM, 12).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        fun label(s: String) = TextView(this).apply { text = s; textSize = 12f; setPadding(0, dp(12), 0, 0) }

        box.addView(help)
        box.addView(getKey)
        box.addView(label("Clave de API de Gemini"))
        box.addView(key)
        box.addView(label("Modelo (déjalo así si no sabes)"))
        box.addView(model)
        box.addView(label("Autos a identificar por minuto (el plan gratis tiene límite)"))
        box.addView(rpm)

        AlertDialog.Builder(this)
            .setTitle(if (firstTime) "Antes de empezar" else "Ajustes")
            .setView(box)
            .setCancelable(!firstTime)
            .setPositiveButton("Guardar") { _, _ ->
                prefs.edit()
                    .putString(GeminiClient.KEY_API, key.text.toString().trim())
                    .putString(GeminiClient.KEY_MODEL, model.text.toString().trim().ifEmpty { GeminiClient.DEFAULT_MODEL })
                    .putInt(GeminiClient.KEY_RPM, rpm.text.toString().toIntOrNull()?.coerceIn(1, 120) ?: 12)
                    .apply()
                Toast.makeText(this, "Guardado", Toast.LENGTH_SHORT).show()
            }
            .apply { if (!firstTime) setNegativeButton("Cancelar", null) }
            .show()
    }

    // ---------- Cámara ----------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            // Misma proporción 4:3 en vista previa y análisis, para que las cajas caigan justo encima.
            val ratio43 = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio43).build())
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(ratio43)
                        .setResolutionStrategy(ResolutionStrategy(Size(960, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(cameraExecutor) { analyze(it) }

            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                Log.e(TAG, "No pude abrir la cámara", e)
                statusChip.text = "No pude abrir la cámara"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Corre en el hilo de la cámara, una vez por cuadro. Un error aquí ya no cierra la app. */
    private fun analyze(proxy: ImageProxy) {
        try {
            analyzeFrame(proxy)
        } catch (e: Throwable) {
            Log.e(TAG, "Error analizando cuadro", e)
            showError("Error: ${e.javaClass.simpleName} ${e.message?.take(80) ?: ""}")
            try { proxy.close() } catch (_: Throwable) {}
        }
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        val rotation = proxy.imageInfo.rotationDegrees
        val raw: Bitmap = try {
            proxy.toBitmap()
        } finally {
            proxy.close()
        }
        val frame = if (rotation == 0) raw else
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
                .also { raw.recycle() }   // libera memoria del cuadro original
        try {
            processFrame(frame)
        } finally {
            frame.recycle()               // libera memoria del cuadro ya usado
        }
    }

    private fun processFrame(frame: Bitmap) {
        if (detectorError != null) return
        val det = detector ?: try {
            CarDetector(this).also { detector = it }
        } catch (e: Throwable) {
            Log.e(TAG, "No pude cargar el detector", e)
            detectorError = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
            showError("No cargó el detector: $detectorError")
            return
        }

        val now = SystemClock.uptimeMillis()
        val dets = det.detect(frame, now)
        val tracks = tracker.update(dets, now)

        maybeIdentify(tracks, frame, now)
        overlay.update(tracker.snapshot(now), frame.width, frame.height)

        // Contador de cuadros por segundo
        frames++
        if (fpsWindowStart == 0L) fpsWindowStart = now
        if (now - fpsWindowStart >= 1000) {
            fps = frames * 1000f / (now - fpsWindowStart)
            frames = 0
            fpsWindowStart = now
            val visible = tracks.count { it.misses == 0 }
            val err = gemini.lastError
            runOnUiThread {
                statusChip.text = when {
                    gemini.apiKey.isEmpty() -> "Falta tu clave de Gemini ⚙"
                    err != null -> "${fps.roundToInt()} fps · $err"
                    else -> "${fps.roundToInt()} fps · $visible a la vista"
                }
                updateCounter()
            }
        }
    }

    /** Elige el auto nuevo más grande y bien visible, y le manda su recorte a Gemini. */
    private fun maybeIdentify(tracks: List<Track>, frame: Bitmap, now: Long) {
        for (t in tracks) {
            if (t.status == Status.FAILED && t.failedAt > 0 && now - t.failedAt > 4000) {
                t.status = Status.NEW; t.failedAt = 0
            }
        }
        if (!gemini.canSend(System.currentTimeMillis())) return
        val frameArea = frame.width.toFloat() * frame.height
        val candidate = tracks
            .filter { it.status == Status.NEW && it.misses == 0 && it.hits >= 4 }
            .filter { it.box.width() * it.box.height() >= frameArea * 0.012f }
            .maxByOrNull { it.box.width() * it.box.height() } ?: return

        val crop = cropFor(candidate.box, frame) ?: return
        candidate.status = Status.LOADING
        gemini.identify(crop) { result ->
            when (result) {
                is GeminiClient.Result.Car -> {
                    candidate.info = result.info
                    candidate.status = Status.DONE
                    identified++
                    totalValue.addAndGet(result.info.midPrice)
                    if (result.info.isRare) {
                        rareCount++
                        val tipo = if (result.info.rarity == "coleccion") "de colección" else "raro"
                        runOnUiThread {
                            Toast.makeText(this, "⭐ ¡Auto $tipo! ${result.info.brand} ${result.info.model}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    runOnUiThread { updateCounter() }
                }
                GeminiClient.Result.NotCar -> candidate.status = Status.NOT_CAR
                is GeminiClient.Result.Error -> {
                    candidate.status = Status.FAILED
                    candidate.failedAt = if (result.retryLater) SystemClock.uptimeMillis() else 0L
                }
            }
        }
    }

    private fun cropFor(box: RectF, frame: Bitmap): Bitmap? {
        val padX = box.width() * 0.12f
        val padY = box.height() * 0.12f
        val r = Rect(
            max(0, (box.left - padX).toInt()),
            max(0, (box.top - padY).toInt()),
            min(frame.width, (box.right + padX).toInt()),
            min(frame.height, (box.bottom + padY).toInt()),
        )
        if (r.width() < 32 || r.height() < 32) return null
        val cut = Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height())
        val longest = max(cut.width, cut.height)
        if (longest <= 768) return cut
        val s = 768f / longest
        return Bitmap.createScaledBitmap(cut, (cut.width * s).toInt(), (cut.height * s).toInt(), true)
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.execute { detector?.close(); detector = null }
        cameraExecutor.shutdown()
    }

    companion object { private const val TAG = "CazaAutos" }
}
