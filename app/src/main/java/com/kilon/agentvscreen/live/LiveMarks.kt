package com.kilon.agentvscreen.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.hypot

data class Spot(val x: Float, val y: Float)

/** What a mark is. Places and lengths are in the pixels of a picture, or, on the [LiveBoard], shares of the screen ([LiveMark.shares]). */
sealed interface Shape {
    /** A frame from corner to corner; [solid]: a highlight without a line around it. */
    data class Box(val a: Spot, val b: Spot, val solid: Boolean = false) : Shape
    /** A circle, or the part of one that starts at [start] degrees (0 is to the right, clockwise) and goes on for [sweep]. */
    data class Round(val at: Spot, val r: Float, val start: Float = 0f, val sweep: Float = 360f) : Shape
    data class Line(val points: List<Spot>) : Shape
    /** Words at a place; without one they are said over the screen like a subtitle. */
    data class Words(val text: String, val at: Spot? = null, val size: Float? = null) : Shape
}

/** Something a model draws over the screen for the user to see. Never input: it reaches no app. */
data class LiveMark(val id: String, val shape: Shape, val color: Int? = null, val fill: Int? = null, val width: Float? = null) {
    /** This mark, made on a picture of [w] x [h] pixels, as shares of the screen: places of its two sides, lengths of its width. */
    fun shares(w: Int, h: Int): LiveMark {
        fun s(p: Spot) = Spot(p.x / w, p.y / h)
        return copy(width = width?.let { it / w }, shape = when (shape) {
            is Shape.Box -> shape.copy(a = s(shape.a), b = s(shape.b))
            is Shape.Round -> shape.copy(at = s(shape.at), r = shape.r / w)
            is Shape.Line -> shape.copy(points = shape.points.map(::s))
            is Shape.Words -> shape.copy(at = shape.at?.let(::s), size = shape.size?.let { it / w })
        })
    }

    val subtitle: Boolean get() = shape is Shape.Words && shape.at == null
}

/**
 * The marks on the screen now. One list for everyone who shows them: the pictures the model gets (it looks for its own
 * marks and draws them again when they are missing) and every window that shows the screen to the user.
 */
class LiveBoard {
    companion object {
        private const val MAX = 64
        internal const val SUBTITLE = "subtitle"
        private fun draftOf(id: String) = "draft:$id"
    }

    private val _marks = MutableStateFlow<List<LiveMark>>(emptyList())
    val marks = _marks.asStateFlow()

    /** Add [m], or put it in place of the one with its id. There is one subtitle: a new one takes its place. */
    fun put(m: LiveMark) = _marks.update { now ->
        val key = if (m.subtitle) SUBTITLE else m.id
        (now.filterNot { it.id == key || it.id == draftOf(m.id) } + m.copy(id = key)).takeLast(MAX)
    }

    /** The mark [id] as far as it has come; null: it was given up. */
    fun draft(id: String, m: LiveMark?) = when {
        m == null -> _marks.update { now -> now.filterNot { it.id == draftOf(id) } }
        m.subtitle -> put(m)
        else -> _marks.update { now ->
            val d = m.copy(id = draftOf(id))
            if (now.any { it.id == d.id }) now.map { if (it.id == d.id) d else it } else (now + d).takeLast(MAX)
        }
    }

    /** Take away the mark [id], or all of them. */
    fun clear(id: String? = null) = _marks.update { now -> if (id == null) emptyList() else now.filterNot { it.id == id } }

    /** The page moved or changed: what was drawn at a place on it points at something else now. */
    fun clearPlaced() = _marks.update { now -> if (now.all { it.subtitle }) now else now.filter { it.subtitle } }

    fun clearSubtitle() = _marks.update { now -> if (now.none { it.subtitle }) now else now.filterNot { it.subtitle } }

    /** Rub out the lines that pass within [r] of [along] (shares of the width). [ratio]: the screen's height over its width. */
    fun rub(along: List<Spot>, r: Float, ratio: Float) = _marks.update { now ->
        now.filterNot { m -> (m.shape as? Shape.Line)?.points?.any { p -> along.any { hypot(p.x - it.x, (p.y - it.y) * ratio) <= r } } == true }
    }
}
