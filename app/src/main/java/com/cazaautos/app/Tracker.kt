package com.cazaautos.app

import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/** Lo que la IA dijo de un auto. */
data class CarInfo(
    val brand: String,
    val model: String,
    val years: String,
    val priceMin: Long,
    val priceMax: Long,
    val confidence: String,
    /** "comun", "poco_comun", "raro" o "coleccion" */
    val rarity: String = "comun",
    /** Nota corta de por qué es raro, ej. "Edición limitada" */
    val note: String = "",
) {
    val isRare: Boolean get() = rarity == "raro" || rarity == "coleccion"
    val midPrice: Long get() = Math.round((priceMin + priceMax) / 2.0 / 1000.0) * 1000
}

enum class Status { NEW, LOADING, DONE, NOT_CAR, FAILED }

/** Un auto que se está siguiendo entre cuadros. */
class Track(val id: Int, box: RectF, var kind: String, now: Long) {
    var box = RectF(box)
    var vx = 0f            // velocidad en px de imagen por ms
    var vy = 0f
    var lastSeen = now
    var hits = 1
    var misses = 0
    @Volatile var status = Status.NEW
    @Volatile var info: CarInfo? = null
    @Volatile var failedAt = 0L
}

/** Copia inmutable que se le pasa a la pantalla para dibujar. */
data class TrackSnapshot(
    val id: Int,
    val box: RectF,
    val vx: Float,
    val vy: Float,
    val time: Long,
    val status: Status,
    val info: CarInfo?,
    val visible: Boolean,
)

data class Detection(val box: RectF, val kind: String, val score: Float)

/**
 * Seguidor sencillo por superposición (IoU). Corre en el hilo de la cámara.
 * Mantiene el mismo id para un auto mientras se mueve, para no volver a preguntarle a la IA.
 */
class Tracker {
    private var nextId = 1
    private val tracks = mutableListOf<Track>()
    /** Autos que se perdieron hace poco; si reaparecen, recuperan su etiqueta. */
    private val recentlyLost = mutableListOf<Track>()

    fun update(dets: List<Detection>, now: Long): List<Track> {
        val unmatchedDets = dets.toMutableList()
        val unmatchedTracks = tracks.toMutableList()

        // Emparejamiento codicioso por mejor IoU
        while (true) {
            var best = 0.25f
            var bt: Track? = null
            var bd: Detection? = null
            for (t in unmatchedTracks) {
                val predicted = predict(t, now)
                for (d in unmatchedDets) {
                    val s = iou(predicted, d.box)
                    if (s > best) { best = s; bt = t; bd = d }
                }
            }
            if (bt == null || bd == null) break
            val dt = max(1L, now - bt.lastSeen).toFloat()
            val oldCx = bt.box.centerX(); val oldCy = bt.box.centerY()
            bt.box = lerp(bt.box, bd.box, 0.7f)
            val nvx = (bt.box.centerX() - oldCx) / dt
            val nvy = (bt.box.centerY() - oldCy) / dt
            bt.vx = bt.vx * 0.6f + nvx * 0.4f
            bt.vy = bt.vy * 0.6f + nvy * 0.4f
            bt.lastSeen = now
            bt.hits++
            bt.misses = 0
            bt.kind = bd.kind
            unmatchedTracks.remove(bt)
            unmatchedDets.remove(bd)
        }

        // Autos que no se vieron en este cuadro
        for (t in unmatchedTracks) {
            t.misses++
            if (t.misses > 10) {
                tracks.remove(t)
                if (t.status == Status.DONE) recentlyLost.add(t)
            }
        }
        recentlyLost.removeAll { now - it.lastSeen > 4000 }

        // Autos nuevos
        for (d in unmatchedDets) {
            val t = Track(nextId++, d.box, d.kind, now)
            // ¿Es uno que acabamos de perder?
            val revived = recentlyLost.maxByOrNull { iou(predict(it, now), d.box) }
            if (revived != null && iou(predict(revived, now), d.box) > 0.15f) {
                t.status = Status.DONE
                t.info = revived.info
                t.hits = 5
                recentlyLost.remove(revived)
            }
            tracks.add(t)
        }
        return tracks
    }

    fun snapshot(now: Long): List<TrackSnapshot> = tracks.map {
        TrackSnapshot(it.id, RectF(it.box), it.vx, it.vy, it.lastSeen, it.status, it.info,
            visible = it.misses <= 3 && it.hits >= 3)
    }

    private fun predict(t: Track, now: Long): RectF {
        val dt = min(300L, now - t.lastSeen).toFloat()
        return RectF(t.box).apply { offset(t.vx * dt, t.vy * dt) }
    }

    companion object {
        fun iou(a: RectF, b: RectF): Float {
            val l = max(a.left, b.left); val t = max(a.top, b.top)
            val r = min(a.right, b.right); val bo = min(a.bottom, b.bottom)
            val inter = max(0f, r - l) * max(0f, bo - t)
            val union = a.width() * a.height() + b.width() * b.height() - inter
            return if (union <= 0f) 0f else inter / union
        }

        fun lerp(a: RectF, b: RectF, f: Float) = RectF(
            a.left + (b.left - a.left) * f,
            a.top + (b.top - a.top) * f,
            a.right + (b.right - a.right) * f,
            a.bottom + (b.bottom - a.bottom) * f,
        )
    }
}
