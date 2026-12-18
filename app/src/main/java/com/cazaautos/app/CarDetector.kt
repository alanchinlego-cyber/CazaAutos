package com.cazaautos.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector

/**
 * Detector de vehículos que corre DENTRO del teléfono (sin internet), 20-30 veces por segundo.
 * Usa EfficientDet-Lite0 de Google MediaPipe.
 */
class CarDetector(context: Context) {
    private val detector: ObjectDetector
    var usingGpu = false
        private set
    private var lastTs = 0L

    init {
        detector = try {
            create(context, Delegate.GPU).also { usingGpu = true }
        } catch (e: Throwable) {
            Log.w(TAG, "GPU no disponible, uso CPU", e)
            create(context, Delegate.CPU)
        }
    }

    private fun create(context: Context, delegate: Delegate): ObjectDetector {
        val base = BaseOptions.builder()
            .setModelAssetPath("efficientdet_lite0.tflite")
            .setDelegate(delegate)
            .build()
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setMaxResults(12)
            .setScoreThreshold(0.35f)
            .setCategoryAllowlist(listOf("car", "truck", "bus", "motorcycle"))
            .build()
        return ObjectDetector.createFromOptions(context, options)
    }

    /** Devuelve las cajas en coordenadas de [bitmap]. */
    fun detect(bitmap: Bitmap, timestampMs: Long): List<Detection> {
        val ts = if (timestampMs <= lastTs) lastTs + 1 else timestampMs
        lastTs = ts
        val result = detector.detectForVideo(BitmapImageBuilder(bitmap).build(), ts)
        return result.detections().mapNotNull { d ->
            val c = d.categories().firstOrNull() ?: return@mapNotNull null
            Detection(RectF(d.boundingBox()), c.categoryName(), c.score())
        }
    }

    fun close() = detector.close()

    companion object { private const val TAG = "CarDetector" }
}
