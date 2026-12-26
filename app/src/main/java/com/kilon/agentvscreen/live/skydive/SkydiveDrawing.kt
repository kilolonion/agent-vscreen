package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.live.LiveMark
import com.kilon.agentvscreen.live.LivePainter
import com.kilon.agentvscreen.live.Shape
import com.kilon.agentvscreen.live.Spot
import org.json.JSONArray
import org.json.JSONObject

/**
 * What Skydive draws, as marks. It knows two sets of tools and mixes them: shapes (`box`, `circle`, `label`…) and a pen
 * (`ink`, with `text1` for words). Places come as `[x, y]`, `{"x":…, "y":…}` or `"x,y"`, in the picture's pixels.
 */
internal object SkydiveDrawing {
    /** What the session offers to draw with. The shapes come as well, offered or not. */
    val TOOLS = listOf("ink", "annotations.clear")
    private const val POINTS = 4096
    private val WORDS = setOf("text1", "text", "label")
    private val KINDS = setOf("label", "platter", "box", "rect", "fill", "circle", "arc", "angle", "line", "polyline", "ink")

    fun draws(type: String): Boolean = type.removePrefix("computer.") in KINDS

    /** The mark [c] describes, whole or as far as it has come; null when there is nothing to draw in it. */
    fun mark(id: String, c: JSONObject): LiveMark? {
        val kind = c.optString("type").removePrefix("computer.")
        val pen = if (kind == "ink") c.optJSONObject("ink") ?: c else c
        val name = c.optString("drawing_id").ifEmpty { id }
        val style = c.optJSONObject("style") ?: JSONObject()
        val fill = LivePainter.colorOf(style.optString("fill"))
        val color = LivePainter.colorOf(pen.optString("color").ifEmpty { style.optString("stroke") }.ifEmpty { style.optString("color") })
        val at = listOf("at", "position", "origin", "center").firstNotNullOfOrNull { spot(c.opt(it)) } ?: spot(c)
        fun mark(s: Shape, width: Double = style.optDouble("width")) = LiveMark(name, s, color, fill, width.takeIf { it.isFinite() && it > 0 }?.toFloat())
        val shape: Shape = when (kind) {
            "label", "platter" -> Shape.Words(c.optString("text").ifEmpty { c.optString("title") }.ifBlank { return null }, at)
            "ink" -> {
                val points = spots(pen.optJSONArray("points"))
                val size = pen.optDouble("size")
                if (pen.optString("tool") !in WORDS) return if (points.isEmpty()) null else mark(Shape.Line(points), size)
                Shape.Words(pen.optString("text").ifBlank { return null }, points.firstOrNull() ?: at, size.takeIf { it.isFinite() && it > 0 }?.toFloat())
            }
            "box", "rect", "fill" -> {
                val a = spot(c.opt("from")) ?: at ?: return null
                val b = spot(c.opt("to")) ?: size(c.opt("size"))?.let { Spot(a.x + it.x, a.y + it.y) } ?: return null
                Shape.Box(a, b, solid = kind == "fill")
            }
            "circle", "arc" -> {
                val r = c.optDouble("radius").takeIf { it.isFinite() && it > 0 } ?: return null
                val from = c.optDouble("start_degrees", 0.0); val to = c.optDouble("end_degrees", 360.0)
                Shape.Round(at ?: return null, r.toFloat(), from.toFloat(), if (kind == "circle") 360f else (to - from).toFloat())
            }
            "line" -> Shape.Line(listOf(spot(c.opt("from")) ?: return null, spot(c.opt("to")) ?: return null))
            "angle" -> Shape.Line(listOf(spot(c.opt("from")) ?: return null, spot(c.opt("vertex")) ?: at ?: return null, spot(c.opt("to")) ?: return null))
            "polyline" -> Shape.Line(spots(c.optJSONArray("points")).ifEmpty { return null })
            else -> return null
        }
        return mark(shape)
    }

    /** Where an eraser went. */
    fun rubbed(c: JSONObject): Pair<List<Spot>, Float> {
        val pen = c.optJSONObject("ink") ?: c
        return spots(pen.optJSONArray("points")) to pen.optDouble("size", 24.0).toFloat().coerceIn(4f, 200f)
    }

    fun tool(c: JSONObject): String = (c.optJSONObject("ink") ?: c).optString("tool")
    fun gesture(c: JSONObject): String = (c.optJSONObject("ink") ?: c).optString("gesture")

    private fun number(o: Any?): Float? = when (o) {
        is Number -> o.toFloat()
        is JSONObject -> number(o.opt("absolute"))
        is String -> o.trim().toFloatOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    fun spot(o: Any?): Spot? = when (o) {
        is JSONArray -> if (o.length() < 2) null else pair(o.opt(0), o.opt(1))
        is JSONObject -> pair(o.opt("x"), o.opt("y"))
        is String -> o.split(',').takeIf { it.size == 2 }?.let { pair(it[0], it[1]) }
        else -> null
    }
    private fun pair(x: Any?, y: Any?): Spot? { return Spot(number(x) ?: return null, number(y) ?: return null) }
    private fun size(o: Any?): Spot? = when (o) {
        is JSONObject -> pair(o.opt("width") ?: o.opt("w"), o.opt("height") ?: o.opt("h"))
        is Number -> pair(o, o)
        else -> spot(o)
    }
    private fun spots(a: JSONArray?): List<Spot> = (0 until minOf(a?.length() ?: 0, POINTS)).mapNotNull { spot(a?.opt(it)) }
}

/** A drawing still being sent: what it began with, and what has been added since. */
internal class SkydiveDraft(type: String, begun: JSONObject?) {
    private val body = JSONObject(begun?.toString() ?: "{}").put("type", type)
    /** Takes one more piece; false when it adds nothing that can be drawn. */
    fun add(field: String, more: Any?): Boolean {
        val pen = body.optJSONObject("ink") ?: body
        when (more) {
            is String -> if (field.isEmpty() || field == "text") pen.put("text", (pen.optString("text") + more).take(4096)) else return false
            is JSONArray -> {
                val points = pen.optJSONArray("points") ?: JSONArray().also { pen.put("points", it) }
                for (i in 0 until more.length()) points.put(more.opt(i))
            }
            else -> return false
        }
        return true
    }
    fun mark(id: String) = SkydiveDrawing.mark(id, body)
}
