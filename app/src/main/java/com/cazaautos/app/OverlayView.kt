package com.cazaautos.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Dibuja las etiquetas flotantes encima de la cámara a 60 fps.
 * Las cajas llegan del detector ~20-30 veces por segundo; aquí se suavizan y se predice
 * el movimiento entre cuadros para que las etiquetas se deslicen sin brincos.
 */
class OverlayView(context: Context) : View(context) {

    @Volatile private var tracks: List<TrackSnapshot> = emptyList()
    @Volatile private var imgW = 1
    @Volatile private var imgH = 1

    private class Tag(var rect: RectF, var alpha: Float = 0f, var lastFrame: Long = 0L)
    private val tags = HashMap<Int, Tag>()
    private var lastDraw = 0L

    private val d = resources.displayMetrics.density
    private val money = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("es-MX")).apply {
        maximumFractionDigits = 0
    }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 18, 18, 20) }
    private val green = Color.rgb(46, 204, 113)
    private val gold = Color.rgb(255, 200, 61)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green }
    private val goldStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gold; style = Paint.Style.STROKE; strokeWidth = 2f * d
    }
    private val noteText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gold; textSize = 12 * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(8, 40, 20); textSize = 11 * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 14 * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val price = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 22 * d; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); textSize = 11 * d
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); strokeWidth = 1.5f * d
    }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 255, 255, 255); strokeWidth = 2.5f * d
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }

    /** Lo llama el hilo de la cámara cada cuadro. */
    fun update(snapshot: List<TrackSnapshot>, imageWidth: Int, imageHeight: Int) {
        tracks = snapshot
        imgW = imageWidth
        imgH = imageHeight
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastDraw == 0L) 16f else min(100f, (now - lastDraw).toFloat())
        lastDraw = now
        val follow = 1f - exp(-dt / 45f)          // qué tan rápido alcanza la etiqueta a su auto
        val fade = dt / 180f

        // Igual que PreviewView en modo FILL_CENTER
        val scale = max(width / imgW.toFloat(), height / imgH.toFloat())
        val ox = (width - imgW * scale) / 2f
        val oy = (height - imgH * scale) / 2f

        val current = tracks
        val seen = HashSet<Int>()
        for (t in current) {
            if (t.status == Status.NOT_CAR) continue
            // Predicción: dónde está el auto AHORA según su velocidad
            val ahead = min(120L, max(0L, now - t.time)).toFloat()
            val target = RectF(
                ox + (t.box.left + t.vx * ahead) * scale,
                oy + (t.box.top + t.vy * ahead) * scale,
                ox + (t.box.right + t.vx * ahead) * scale,
                oy + (t.box.bottom + t.vy * ahead) * scale,
            )
            val tag = tags.getOrPut(t.id) { Tag(RectF(target)) }
            tag.rect = Tracker.lerp(tag.rect, target, follow)
            tag.alpha = if (t.visible) min(1f, tag.alpha + fade) else max(0f, tag.alpha - fade)
            tag.lastFrame = now
            seen.add(t.id)
            if (tag.alpha > 0.01f) {
                try { drawTag(canvas, tag.rect, tag.alpha, t, now) } catch (_: Throwable) {}
            }
        }
        // Etiquetas de autos que ya se fueron: desvanecer
        val it = tags.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in seen) {
                e.value.alpha -= fade
                if (e.value.alpha <= 0f) it.remove()
            }
        }
        if (tags.isNotEmpty()) postInvalidateOnAnimation()
    }

    private fun drawTag(c: Canvas, box: RectF, alpha: Float, t: TrackSnapshot, now: Long) {
        val a = (alpha * 255).toInt()

        // Esquinas suaves alrededor del auto
        corner.alpha = (a * 0.6f).toInt()
        val L = min(box.width(), box.height()) * 0.18f
        c.drawLine(box.left, box.top, box.left + L, box.top, corner)
        c.drawLine(box.left, box.top, box.left, box.top + L, corner)
        c.drawLine(box.right, box.top, box.right - L, box.top, corner)
        c.drawLine(box.right, box.top, box.right, box.top + L, corner)
        c.drawLine(box.left, box.bottom, box.left + L, box.bottom, corner)
        c.drawLine(box.left, box.bottom, box.left, box.bottom - L, corner)
        c.drawLine(box.right, box.bottom, box.right - L, box.bottom, corner)
        c.drawLine(box.right, box.bottom, box.right, box.bottom - L, corner)

        // Contenido de la etiqueta
        val info = t.info
        val rare = info?.isRare == true
        val badgeLabel: String
        val titleText: String
        val priceText: String?
        var noteLine: String? = null
        when {
            info != null -> {
                if (rare) {
                    badgeLabel = if (info.rarity == "coleccion") "★ COLECCIÓN" else "★ RARO"
                    titleText = "${info.brand} ${info.model}".trim() + if (info.years.isNotBlank()) " · ${info.years}" else ""
                    noteLine = info.note.ifBlank { null }
                } else {
                    badgeLabel = info.years.ifBlank { "—" }
                    titleText = "${info.brand} ${info.model}".trim()
                }
                priceText = (if (info.confidence == "baja") "≈ " else "") + money.format(info.midPrice)
            }
            t.status == Status.FAILED -> {
                badgeLabel = "!"; titleText = "No se pudo identificar"; priceText = null
            }
            else -> {
                val dots = ".".repeat(((now / 350) % 4).toInt())
                badgeLabel = "IA"; titleText = "Identificando$dots"; priceText = null
            }
        }

        val pad = 10 * d
        val badgeW = badgeText.measureText(badgeLabel) + 12 * d
        val badgeH = 18 * d
        val row1W = badgeW + 8 * d + title.measureText(titleText)
        val mxnW = small.measureText(" MXN")
        val row2W = if (priceText != null) price.measureText(priceText) + mxnW else 0f
        val row3W = if (noteLine != null) noteText.measureText(noteLine) else 0f
        val w = max(max(row1W, row2W), row3W) + pad * 2
        val priceH = if (priceText != null) 6 * d + (price.descent() - price.ascent()) else 0f
        val noteH = if (noteLine != null) 4 * d + (noteText.descent() - noteText.ascent()) else 0f
        val h = pad * 2 + badgeH + priceH + noteH

        // Posición: arriba del auto, centrada, sin salirse de la pantalla
        val gap = 14 * d
        var left = box.centerX() - w / 2
        left = left.coerceIn(8 * d, max(8 * d, width - w - 8 * d))
        var top = box.top - gap - h
        if (top < 8 * d) top = box.top + 8 * d            // si no cabe arriba, va adentro de la caja
        val r = RectF(left, top, left + w, top + h)

        // Línea que une la etiqueta con el auto
        line.alpha = (a * 0.8f).toInt()
        if (r.bottom < box.top) {
            c.drawLine(box.centerX(), r.bottom, box.centerX(), box.top + 4 * d, line)
            c.drawCircle(box.centerX(), box.top + 4 * d, 3 * d, line)
        }

        bg.alpha = (a * 0.85f).toInt()
        c.drawRoundRect(r, 12 * d, 12 * d, bg)
        if (rare) {
            goldStroke.alpha = a
            c.drawRoundRect(r, 12 * d, 12 * d, goldStroke)
        }

        // Fila 1: insignia verde + nombre
        val bx = r.left + pad
        val by = r.top + pad
        badge.color = if (rare) gold else green
        badge.alpha = a
        c.drawRoundRect(RectF(bx, by, bx + badgeW, by + badgeH), 5 * d, 5 * d, badge)
        badgeText.alpha = a
        c.drawText(badgeLabel, bx + 6 * d, by + badgeH / 2 - (badgeText.ascent() + badgeText.descent()) / 2, badgeText)
        title.alpha = a
        c.drawText(titleText, bx + badgeW + 8 * d, by + badgeH / 2 - (title.ascent() + title.descent()) / 2, title)

        // Fila 2: precio grande
        if (priceText != null) {
            price.alpha = a
            val py = by + badgeH + 6 * d - price.ascent()
            c.drawText(priceText, bx, py, price)
            small.alpha = (a * 0.8f).toInt()
            c.drawText(" MXN", bx + price.measureText(priceText), py, small)
        }

        // Fila 3: por qué es raro
        if (noteLine != null) {
            noteText.alpha = a
            c.drawText(noteLine, bx, r.bottom - pad - noteText.descent(), noteText)
        }
    }
}
