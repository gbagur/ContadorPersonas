package com.contadorpersonas.counting

import com.contadorpersonas.vision.Box

enum class LineOrientation { HORIZONTAL, VERTICAL }

/**
 * A→B: de la mitad superior a la inferior (línea horizontal) o de izquierda a derecha (línea vertical).
 * B→A: el sentido opuesto.
 */
enum class Direction { A_TO_B, B_TO_A }

/** Vista mínima de un track que necesita el contador. */
data class TrackPoint(val id: Int, val box: Box, val confirmed: Boolean)

/**
 * Cuenta cruces de una línea fija ubicada en el centro de la imagen (posición 0.5),
 * horizontal o vertical, con banda de histéresis.
 *
 * - Lado A: y < 0.5 − banda (horizontal) o x < 0.5 − banda (vertical).
 * - Lado B: y > 0.5 + banda (horizontal) o x > 0.5 + banda (vertical).
 * - Se cuenta un cruce cuando el punto "pies" de un track pasa de un lado definido al otro.
 * - Cada track se cuenta como máximo una vez por sentido.
 * - Si el cruce ocurre mientras el track todavía no está confirmado, queda pendiente y se
 *   emite al confirmarse.
 */
class LineCounter(
    var orientation: LineOrientation = LineOrientation.HORIZONTAL,
    var halfBand: Float = 0.03f,
    var roi: Box = Box.FULL,
    val position: Float = 0.5f,
) {
    private class State(var side: Int, val counted: MutableSet<Direction> = HashSet(2), var pending: Direction? = null)

    private val states = HashMap<Int, State>()

    fun reset() = states.clear()

    /** Procesa los tracks asociados en el cuadro actual; devuelve los cruces detectados. */
    fun update(tracks: List<TrackPoint>, aliveIds: Set<Int>): List<Direction> {
        val out = ArrayList<Direction>(2)
        for (t in tracks) {
            val fx = t.box.footX
            val fy = t.box.footY
            if (!roi.contains(fx, fy)) continue
            val c = if (orientation == LineOrientation.HORIZONTAL) fy else fx
            val side = when {
                c < position - halfBand -> -1
                c > position + halfBand -> 1
                else -> 0
            }
            val st = states[t.id]
            if (side == 0) {
                if (st != null && t.confirmed) emitPending(st, out)
                continue
            }
            if (st == null) {
                states[t.id] = State(side)
                continue
            }
            if (st.side != side) {
                val dir = if (st.side == -1) Direction.A_TO_B else Direction.B_TO_A
                st.side = side
                if (dir !in st.counted) {
                    if (t.confirmed) {
                        st.counted.add(dir)
                        out.add(dir)
                    } else {
                        st.pending = dir
                    }
                }
            }
            if (t.confirmed) emitPending(st, out)
        }
        // Olvida los tracks que ya no existen.
        if (states.size > aliveIds.size) states.keys.retainAll(aliveIds)
        return out
    }

    private fun emitPending(st: State, out: MutableList<Direction>) {
        val p = st.pending ?: return
        st.pending = null
        if (st.counted.add(p)) out.add(p)
    }
}
