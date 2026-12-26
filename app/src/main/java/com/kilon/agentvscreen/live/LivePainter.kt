package com.kilon.agentvscreen.live

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.ceil

/**
 * Draws marks and the pointer, the same for the model's pictures and for the user's windows, whatever size either is:
 * every measure is a share of the short side ([unit] is one dp of a phone 360 dp wide). One instance per thread.
 */
class LivePainter {
    companion object {
        /** A colour as a model names it; null when it is none. */
        fun colorOf(name: String?): Int? = when (val n = name?.trim()?.lowercase()) {
            null, "" -> null
            "red" -> 0xFFFF4D5E.toInt()
            "orange" -> 0xFFFF8A1F.toInt()
            "yellow", "gold" -> 0xFFFFC53D.toInt()
            "green" -> 0xFF22C58B.toInt()
            "cyan", "teal" -> 0xFF1FC7E0.toInt()
            "blue" -> 0xFF3B82FF.toInt()
            "purple", "violet", "primary" -> VIOLET
            "pink", "magenta" -> 0xFFFF6BB5.toInt()
            "gray", "grey", "secondary" -> 0xFF7C869B.toInt()
            "white" -> Color.WHITE
            "black" -> Color.BLACK
            else -> if (Regex("#[0-9a-f]{6}([0-9a-f]{2})?").matches(n)) (n.substring(1, 7).toInt(16) or 0xFF000000.toInt()) else null
        }

        /** The size of what is written, in units. */
        private const val LETTER = 14f
        private const val VIOLET = 0xFF7B6CFF.toInt()
        private const val INK = 0xF0211B3D.toInt()

        /** A block of words: where it would like to be, and what may not lie over what. */
        internal interface Block { val left: Float; val right: Float; val high: Float; val gap: Float; fun wish(bottom: Float): Float }

        /**
         * The top of each block between [top] and [bottom], as near as can be to where it wants to be and over no other. Those
         * that were there first keep their places; when there is no room for all, the oldest go.
         */
        internal fun <B : Block> arrange(blocks: List<B>, top: Float, bottom: Float): List<Pair<B, Float>> {
            for (from in blocks.indices) {
                val placed = ArrayList<Pair<B, Float>>()
                val all = blocks.drop(from).all { b -> free(b, placed, top, bottom)?.let { placed.add(b to it) } ?: false }
                if (all) return placed
            }
            return blocks.takeLast(1).map { it to top } // taller than the screen
        }

        private fun free(b: Block, placed: List<Pair<Block, Float>>, top: Float, bottom: Float): Float? {
            val last = bottom - b.high
            if (last < top) return null
            val beside = placed.filter { (o, _) -> o.left < b.right && b.left < o.right }
            val wish = b.wish(bottom).coerceIn(top, last)
            // Free room ends at a block or an edge, so the nearest free place is the wish itself or right against a block.
            return (listOf(wish) + beside.flatMap { (o, y) -> listOf(y - b.high - b.gap, y + o.high + b.gap) })
                .filter { y -> y in top..last && beside.none { (o, oy) -> y < oy + o.high && oy < y + b.high } }
                .minByOrNull { kotlin.math.abs(it - wish) }
        }

        private fun light(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) > 165
        private fun faded(c: Int, a: Float) = Color.argb((Color.alpha(c) * a).toInt(), Color.red(c), Color.green(c), Color.blue(c))
    }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    fun unit(w: Float, h: Float) = minOf(w, h) / 360f

    /**
     * [subtitles]: also what is said without a place. [least]: no letters smaller than this. [foot]: pixels at the bottom
     * that something else covers. Shapes first, words on top of them and clear of each other.
     */
    fun marks(c: Canvas, w: Float, h: Float, marks: List<LiveMark>, subtitles: Boolean, least: Float = 0f, foot: Float = 0f) {
        if (w <= 0f || h <= 0f) return
        val u = unit(w, h)
        for (m in marks) if (m.shape !is Shape.Words) shape(c, w, h, u, m)
        val said = marks.filter { it.shape is Shape.Words && it.shape.text.isNotBlank() && (subtitles || !it.subtitle) }.map { Label(it, it.shape as Shape.Words, w, h, maxOf(u, least / LETTER)) }
        val top = 34 * u
        val bottom = h - maxOf(26 * u, foot)
        for ((l, y) in arrange(said, top, bottom)) l.draw(c, y)
    }

    private fun fill(color: Int) { p.style = Paint.Style.FILL; p.color = color }
    private fun line(color: Int, width: Float) { p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = width }

    private fun shape(c: Canvas, w: Float, h: Float, u: Float, m: LiveMark) {
        val tint = m.color ?: VIOLET
        val path = Path()
        when (val s = m.shape) {
            is Shape.Box -> {
                val r = RectF(minOf(s.a.x, s.b.x) * w, minOf(s.a.y, s.b.y) * h, maxOf(s.a.x, s.b.x) * w, maxOf(s.a.y, s.b.y) * h)
                val round = minOf(9 * u, r.width() / 2, r.height() / 2)
                if (s.solid) { fill(faded(m.fill ?: m.color ?: 0xFFFFC53D.toInt(), 0.38f)); c.drawRoundRect(r, round, round, p); return }
                path.addRoundRect(r, round, round, Path.Direction.CW)
            }
            is Shape.Round -> {
                val x = s.at.x * w; val y = s.at.y * h; val r = (s.r * w).coerceIn(3 * u, maxOf(w, h))
                if (s.sweep >= 360f) path.addCircle(x, y, r, Path.Direction.CW) else path.addArc(x - r, y - r, x + r, y + r, s.start, s.sweep)
            }
            is Shape.Line -> {
                if (s.points.isEmpty()) return
                s.points.forEachIndexed { i, q -> if (i == 0) path.moveTo(q.x * w, q.y * h) else path.lineTo(q.x * w, q.y * h) }
                // A line of one point is a dot.
                if (s.points.size == 1) path.lineTo(s.points[0].x * w + 0.1f, s.points[0].y * h)
            }
            is Shape.Words -> return
        }
        m.fill?.let { fill(faded(it, 0.22f)); c.drawPath(path, p) }
        val thick = ((m.width ?: 0f) * w).coerceIn(2.6f * u, 14 * u)
        line(if (light(tint)) 0x99211B3D.toInt() else 0xE6FFFFFF.toInt(), thick + 2.2f * u); c.drawPath(path, p)
        line(tint, thick); c.drawPath(path, p)
    }

    /** Words in their box, measured for a picture of [w] x [h]. */
    private inner class Label(private val m: LiveMark, private val s: Shape.Words, w: Float, h: Float, private val u: Float) : Block {
        private val back = m.fill?.let { faded(it, 0.94f) } ?: INK
        private val padX = 11 * u
        private val padY = 7 * u
        private val ink = TextPaint(words).apply {
            textSize = ((s.size ?: 0f) * w).coerceIn(LETTER * u, 26 * u)
            color = if (light(back)) INK or 0xFF000000.toInt() else Color.WHITE
        }
        private val text: StaticLayout
        override val left: Float
        override val right: Float
        override val high: Float
        override val gap get() = 5 * u
        private val at = s.at?.let { it.y * h - padY }
        init {
            val said = s.text.trim().take(600)
            val edge = 8 * u
            val room = minOf(w - 2 * (edge + padX), 320 * u).toInt().coerceAtLeast(1)
            val wide = ceil(Layout.getDesiredWidth(said, ink)).toInt().coerceIn(1, room)
            text = StaticLayout.Builder.obtain(said, 0, said.length, ink, wide).setIncludePad(false).setLineSpacing(2 * u, 1f)
                .setMaxLines(if (m.subtitle) 4 else 8).setEllipsize(TextUtils.TruncateAt.END).build()
            val bw = wide + 2 * padX
            left = (if (s.at == null) (w - bw) / 2 else s.at.x * w - padX).coerceIn(edge, maxOf(edge, w - bw - edge))
            right = left + bw
            high = text.height + 2 * padY
        }
        override fun wish(bottom: Float) = at ?: (bottom - high)

        fun draw(c: Canvas, y: Float) {
            val box = RectF(left, y, right, y + high)
            val round = minOf(13 * u, high / 2)
            fill(back); c.drawRoundRect(box, round, round, p)
            val tint = m.color?.takeIf { it != Color.WHITE && it != Color.BLACK && m.fill == null }
            line(tint ?: 0x33FFFFFF, (if (tint != null) 1.6f else 0.8f) * u); c.drawRoundRect(box, round, round, p)
            c.save(); c.translate(left + padX, y + padY); text.draw(c); c.restore()
        }
    }

    private val arrow = Path().apply { moveTo(0f, 0f); lineTo(0f, 17.2f); lineTo(4.4f, 13.4f); lineTo(7.2f, 19.6f); lineTo(10.3f, 18.2f); lineTo(7.5f, 12.2f); lineTo(13.2f, 11.8f); close() }

    /** The pointer with its tip at [x], [y] (pixels). [down]: a finger is on the screen there. */
    fun pointer(c: Canvas, x: Float, y: Float, u: Float, down: Boolean, color: Int = VIOLET, alpha: Float = 1f) {
        if (down) { fill(faded(color, 0.25f * alpha)); c.drawCircle(x, y, 17 * u, p); line(faded(color, 0.8f * alpha), 1.6f * u); c.drawCircle(x, y, 17 * u, p) }
        c.save(); c.translate(x, y); c.scale(1.25f * u, 1.25f * u)
        line(faded(Color.WHITE, alpha), 3.4f); c.drawPath(arrow, p)
        fill(faded(color, alpha)); c.drawPath(arrow, p)
        c.restore()
    }
}
