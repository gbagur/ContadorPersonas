package com.contadorpersonas.vision

import kotlin.math.max
import kotlin.math.min

/** Rectángulo en coordenadas normalizadas [0,1] del cuadro completo (orientado "derecho"). */
data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val w: Float get() = x2 - x1
    val h: Float get() = y2 - y1
    val cx: Float get() = (x1 + x2) / 2f
    val cy: Float get() = (y1 + y2) / 2f
    val area: Float get() = max(0f, w) * max(0f, h)

    /** Punto de referencia para el conteo: centro inferior (los pies). */
    val footX: Float get() = cx
    val footY: Float get() = y2

    fun iou(o: Box): Float {
        val ix1 = max(x1, o.x1)
        val iy1 = max(y1, o.y1)
        val ix2 = min(x2, o.x2)
        val iy2 = min(y2, o.y2)
        val iw = max(0f, ix2 - ix1)
        val ih = max(0f, iy2 - iy1)
        val inter = iw * ih
        val union = area + o.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    fun contains(x: Float, y: Float): Boolean = x in x1..x2 && y in y1..y2

    companion object {
        val FULL = Box(0f, 0f, 1f, 1f)
        fun fromCenter(cx: Float, cy: Float, w: Float, h: Float) =
            Box(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }
}

data class Detection(val box: Box, val score: Float)

/** Non-maximum suppression clásica. */
fun nms(dets: List<Detection>, iouThr: Float): List<Detection> {
    val sorted = dets.sortedByDescending { it.score }
    val keep = ArrayList<Detection>(sorted.size)
    val removed = BooleanArray(sorted.size)
    for (i in sorted.indices) {
        if (removed[i]) continue
        val a = sorted[i]
        keep.add(a)
        for (j in i + 1 until sorted.size) {
            if (!removed[j] && a.box.iou(sorted[j].box) > iouThr) removed[j] = true
        }
    }
    return keep
}
