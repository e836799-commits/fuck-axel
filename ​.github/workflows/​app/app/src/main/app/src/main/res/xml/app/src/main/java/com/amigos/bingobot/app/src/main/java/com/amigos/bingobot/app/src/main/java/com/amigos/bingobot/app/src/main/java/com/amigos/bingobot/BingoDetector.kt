package com.amigos.bingobot

import java.nio.ByteBuffer
import java.util.Collections
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Un dígito reducido a una cuadrícula DW x DH (0..1 = cuánta tinta hay en cada casilla). */
class Glyph(val grid: FloatArray, val aspect: Float)

/** Bola azul completa y sólida (las huecas/pasadas se ignoran). */
class Ball(val cx: Int, val cy: Int, val glyphs: List<Glyph>)

/** Opción de abajo. glyphs = null si ahora mismo no tiene número legible. */
class Card(val cx: Int, val cy: Int, val glyphs: List<Glyph>?)

class Frame(val balls: List<Ball>, val cards: List<Card>)

/**
 * Lee la pantalla del bingo sin OCR: compara la FORMA de los números de las bolas
 * (blanco sobre azul) con la de los números de las 4 tarjetas (oscuro sobre blanco),
 * dígito a dígito. Todas las coordenadas son de la imagen capturada.
 */
object BingoDetector {
    const val DW = 10
    const val DH = 16
    private const val S = 2

    private var mask = BooleanArray(0)
    private var visited = BooleanArray(0)
    private var stack = IntArray(0)
    private var ink = BooleanArray(0)

    private lateinit var buf: ByteBuffer
    private var rs = 0
    private var ps = 0

    private fun px(x: Int, y: Int): Int {
        val o = y * rs + x * ps
        return ((buf.get(o).toInt() and 0xFF) shl 16) or
            ((buf.get(o + 1).toInt() and 0xFF) shl 8) or
            (buf.get(o + 2).toInt() and 0xFF)
    }

    private fun isBlue(c: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return r in 26..84 && g in 116..169 && b in 181..229
    }

    private fun ensure(n: Int) {
        if (mask.size < n) {
            mask = BooleanArray(n)
            visited = BooleanArray(n)
            stack = IntArray(n)
        }
    }

    /** Zonas conectadas de `mask` -> cajas [minX, minY, maxX, maxY, n] en celdas. */
    private fun components(gw: Int, gh: Int): ArrayList<IntArray> {
        val res = ArrayList<IntArray>()
        java.util.Arrays.fill(visited, 0, gw * gh, false)
        for (start in 0 until gw * gh) {
            if (!mask[start] || visited[start]) continue
            var sp = 0
            stack[sp++] = start
            visited[start] = true
            var n = 0
            var minX = gw; var maxX = -1; var minY = gh; var maxY = -1
            while (sp > 0) {
                val cur = stack[--sp]
                val cx = cur % gw
                val cy = cur / gw
                n++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0 && mask[cur - 1] && !visited[cur - 1]) { visited[cur - 1] = true; stack[sp++] = cur - 1 }
                if (cx < gw - 1 && mask[cur + 1] && !visited[cur + 1]) { visited[cur + 1] = true; stack[sp++] = cur + 1 }
                if (cy > 0 && mask[cur - gw] && !visited[cur - gw]) { visited[cur - gw] = true; stack[sp++] = cur - gw }
                if (cy < gh - 1 && mask[cur + gw] && !visited[cur + gw]) { visited[cur + gw] = true; stack[sp++] = cur + gw }
            }
            res.add(intArrayOf(minX, minY, maxX, maxY, n))
        }
        return res
    }

    /** Convierte la "tinta" de un rectángulo en uno o varios dígitos normalizados. */
    private inline fun glyphs(x0: Int, y0: Int, x1: Int, y1: Int, isInk: (Int, Int) -> Boolean): List<Glyph>? {
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 6) return null
        if (ink.size < w * h) ink = BooleanArray(w * h)
        val colHas = BooleanArray(w)
        var total = 0
        for (yy in 0 until h) {
            for (xx in 0 until w) {
                val v = isInk(x0 + xx, y0 + yy)
                ink[yy * w + xx] = v
                if (v) { total++; colHas[xx] = true }
            }
        }
        if (total < 12) return null

        val segs = ArrayList<IntArray>()
        var st = -1
        for (xx in 0..w) {
            val has = xx < w && colHas[xx]
            if (has && st < 0) st = xx
            if (!has && st >= 0) {
                if (xx - st >= 2) segs.add(intArrayOf(st, xx))
                st = -1
            }
        }
        if (segs.isEmpty() || segs.size > 3) return null

        val out = ArrayList<Glyph>()
        for (sg in segs) {
            var ya = h
            var yb = -1
            for (yy in 0 until h) {
                for (xx in sg[0] until sg[1]) {
                    if (ink[yy * w + xx]) {
                        if (yy < ya) ya = yy
                        if (yy > yb) yb = yy
                    }
                }
            }
            val gh = yb - ya + 1
            val gw = sg[1] - sg[0]
            if (gh < 6) return null
            val g = FloatArray(DW * DH)
            for (i in 0 until DH) {
                val r0 = ya + i * gh / DH
                var r1 = ya + (i + 1) * gh / DH
                if (r1 <= r0) r1 = r0 + 1
                for (j in 0 until DW) {
                    val c0 = sg[0] + j * gw / DW
                    var c1 = sg[0] + (j + 1) * gw / DW
                    if (c1 <= c0) c1 = c0 + 1
                    var cnt = 0
                    var tot = 0
                    for (yy in r0 until r1) {
                        for (xx in c0 until c1) {
                            tot++
                            if (ink[yy * w + xx]) cnt++
                        }
                    }
                    g[i * DW + j] = cnt.toFloat() / tot
                }
            }
            out.add(Glyph(g, gw.toFloat() / gh))
        }
        return out
    }

    /** Distancia entre dos números (0 = idénticos). 9 = no comparables. */
    fun dist(a: List<Glyph>, b: List<Glyph>): Float {
        if (a.size != b.size) return 9f
        var mx = 0f
        var sum = 0f
        for (i in a.indices) {
            val ga = a[i]
            val gb = b[i]
            if (abs(ga.aspect - gb.aspect) / max(ga.aspect, gb.aspect) > 0.45f) return 9f
            var s = 0f
            for (k in 0 until DW * DH) s += abs(ga.grid[k] - gb.grid[k])
            val d = s / (DW * DH)
            if (d > mx) mx = d
            sum += d
        }
        return mx * 0.7f + (sum / a.size) * 0.3f
    }

    fun analyze(buffer: ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int): Frame {
        buf = buffer
        rs = rowStride
        ps = pixelStride
        val gw = w / S
        val gh = h / S
        ensure(gw * gh)

        // ---- 1) Bolas azules sólidas ----
        java.util.Arrays.fill(mask, 0, gw * gh, false)
        val gy0 = (gh * 0.22f).toInt()
        val gy1 = (gh * 0.93f).toInt()
        for (gy in gy0 until gy1) {
            for (gx in 0 until gw) {
                if (isBlue(px(gx * S, gy * S))) mask[gy * gw + gx] = true
            }
        }
        val blueComps = components(gw, gh)

        val laneYs = ArrayList<Int>()
        val balls = ArrayList<Ball>()
        for (c in blueComps) {
            val approxH = (c[3] - c[1] + 1) * S
            if (approxH < w * 0.08f || approxH > w * 0.22f) continue

            // Se afina la caja a resolución completa
            val sx0 = max(0, c[0] * S - 3)
            val sx1 = min(w - 1, (c[2] + 1) * S + 3)
            val sy0 = max(0, c[1] * S - 3)
            val sy1 = min(h - 1, (c[3] + 1) * S + 3)
            var x0 = Int.MAX_VALUE; var x1 = -1; var y0 = Int.MAX_VALUE; var y1 = -1
            for (y in sy0..sy1) {
                for (x in sx0..sx1) {
                    if (isBlue(px(x, y))) {
                        if (x < x0) x0 = x
                        if (x > x1) x1 = x
                        if (y < y0) y0 = y
                        if (y > y1) y1 = y
                    }
                }
            }
            if (x1 < 0) continue
            val bw = x1 - x0 + 1
            val bh = y1 - y0 + 1
            laneYs.add((y0 + y1) / 2)

            // Bola "completa" = redonda del todo (no recortada al entrar por la derecha)
            val aspect = bw.toFloat() / bh
            if (aspect < 0.92f || aspect > 1.12f) continue

            val ccx = (x0 + x1) / 2f
            val ccy = (y0 + y1) / 2f
            val rad = min(bw, bh) / 2f
            val lim = (0.80f * rad) * (0.80f * rad)
            val gl = glyphs(x0, y0, x1 + 1, y1 + 1) { x, y ->
                val dx = x - ccx
                val dy = y - ccy
                if (dx * dx + dy * dy > lim) {
                    false
                } else {
                    val p = px(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    min(r, min(g, b)) > 185
                }
            }
            if (gl != null) balls.add(Ball(ccx.toInt(), ccy.toInt(), gl))
        }
        if (balls.isEmpty() || laneYs.isEmpty()) return Frame(balls, emptyList())

        // ---- 2) Tarjetas blancas de abajo y su número ----
        val laneB = Collections.max(laneYs) + (w * 0.08f).toInt()
        java.util.Arrays.fill(mask, 0, gw * gh, false)
        val wy0 = laneB / S
        for (gy in wy0 until gy1) {
            for (gx in 0 until gw) {
                val p = px(gx * S, gy * S)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (min(r, min(g, b)) >= 253) mask[gy * gw + gx] = true
            }
        }
        val whiteComps = components(gw, gh)
        val cards = ArrayList<Card>()
        for (c in whiteComps) {
            val x0 = c[0] * S
            val x1 = (c[2] + 1) * S
            val y0 = c[1] * S
            val y1 = (c[3] + 1) * S
            val cw = x1 - x0
            val ch = y1 - y0
            if (cw < w * 0.25f || cw > w * 0.5f) continue
            if (ch < cw * 0.7f || ch > cw * 1.4f) continue
            val mx = (cw * 0.1f).toInt()
            val my = (ch * 0.1f).toInt()
            val gl = glyphs(x0 + mx, y0 + my, x1 - mx, y1 - my) { x, y ->
                val p = px(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                r < 90 && g < 100 && b < 110
            }
            cards.add(Card((x0 + x1) / 2, (y0 + y1) / 2, gl))
        }
        return Frame(balls, cards)
    }
}
