// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlinx.coroutines.channels.Channel

/** Moves the [Glide]s of one display, once a frame while there are any. Main thread. */
@Stable
internal class Glides {
    private val live = LinkedHashSet<Glide>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** How far apart the latest frames were. It is kept from one movement to the next. */
    private val gaps = ArrayDeque(listOf(16_000_000L))
    private var last: Long? = null

    /** Android's animation scale. At 0 everything is where it goes at once. */
    var scale = 1f

    internal fun start(glide: Glide) {
        live += glide
        wake.trySend(Unit)
    }

    internal fun stop(glide: Glide) {
        live -= glide
    }

    val moving: Boolean get() = live.isNotEmpty()

    suspend fun run() {
        while (true) {
            if (live.isEmpty()) {
                last = null
                wake.receive()
            } else withFrameNanos { now ->
                val by = since(now)
                live.toList().forEach { if (it.step(by, scale)) live -= it }
            }
        }
    }

    /**
     * How far this frame moves things on. The finger left between two frames, so the first one already shows it moving. A frame that is
     * long in coming, because something had to be composed, holds things up for a moment instead of making them jump.
     */
    private fun since(now: Long): Long {
        val gap = last?.let { now - it }
        last = now
        if (gap != null) gaps += gap
        while (gaps.size > 4) gaps.removeFirst()
        val usual = gaps.min()
        return gap?.takeIf { it < usual * 5 / 2 } ?: usual
    }
}

/**
 * A number that follows a finger, and after it a critically damped spring: it keeps its speed, never overshoots, and can be caught or
 * sent elsewhere at any moment. Read [value] while drawing or placing, not while composing.
 *
 * @param response roughly how long it takes, in seconds.
 * @param near how close to [target] counts as there.
 */
@Stable
internal class Glide(
    private val all: Glides, initial: Double = 0.0, private val response: Double = CARRY, private val near: Double = 0.3,
) {
    var value by mutableDoubleStateOf(initial)
        private set
    var target by mutableDoubleStateOf(initial)
        private set
    var speed = 0.0
        private set
    var moving by mutableStateOf(false)
        private set
    /** It runs on by itself after a flick, until a finger stops it. */
    var thrown = false
    private var time = response
    private var from = 0.0
    private var push = 0.0
    private var passed = 0L

    /** There at once: a finger is holding it. */
    fun set(to: Double) {
        all.stop(this)
        moving = false
        value = to
        target = to
        speed = 0.0
    }

    /** To [to] from wherever it is, at the speed it has, or at [speed] when a finger let go of it. */
    fun to(to: Double, speed: Double = this.speed, response: Double = this.response) {
        if (all.scale <= 0f) return set(to)
        if (!moving && to == value && speed == 0.0) {
            target = to
            return
        }
        target = to
        from = value - to
        // Android's animation scale stretches the time in here, but not the finger that let go.
        push = speed * all.scale
        // Any faster than this at the target, and it would go past it.
        time = if (push * from < 0) minOf(response, 2 * PI * abs(from) / abs(push)) else response
        this.speed = speed
        passed = 0
        moving = true
        all.start(this)
    }

    /** What it counts from has moved by [by]: nothing is seen of it. */
    fun shift(by: Double) {
        value += by
        target += by
    }

    /** Moves on by [nanos]. True when it has arrived. */
    internal fun step(nanos: Long, scale: Float): Boolean {
        passed += nanos
        val t = if (scale > 0f) passed / (scale * 1e9) else Double.MAX_VALUE
        val w = 2 * PI / time
        val b = push + w * from
        val fade = exp(-w * t)
        val left = if (fade == 0.0) 0.0 else (from + b * t) * fade
        speed = if (fade == 0.0) 0.0 else (b - w * (from + b * t)) * fade / scale
        if (abs(left) < near && abs(speed) < near * 20) {
            value = target
            speed = 0.0
            moving = false
            return true
        }
        value = target + left
        return false
    }

    companion object {
        /** What carries a window, and what is only drawn on. */
        const val CARRY = 0.36
        const val INK = 0.18

        /** Thrown harder it arrives sooner, never further: the spring stiffens instead of overshooting. */
        fun arrival(from: Double, to: Double, speed: Double): Double {
            val toward = if ((to - from) * speed > 0) abs(speed) else 0.0
            return if (toward == 0.0) CARRY else (2 * PI * abs(to - from) / toward).coerceIn(0.14, CARRY)
        }

        /** Resistance past an end: how far to draw for a finger that is [over] beyond it. */
        fun rubber(over: Double, size: Double): Double = sign(over) * (1 - 1 / (abs(over) * 0.55 / size + 1)) * size
    }
}

/** A finger's speed over its last 80 ms. One that rested before it left has none. */
internal class Pace {
    private val points = ArrayDeque<Triple<Long, Float, Float>>()

    fun add(millis: Long, x: Float, y: Float) {
        points += Triple(millis, x, y)
        while (points.size > 2 && millis - points.first().first > 80) points.removeFirst()
    }

    /** Pixels a second at [millis], when it left. */
    fun at(millis: Long): Pair<Double, Double> {
        val a = points.firstOrNull() ?: return 0.0 to 0.0
        val b = points.last()
        if (b.first == a.first || millis - b.first > 60) return 0.0 to 0.0
        val seconds = (b.first - a.first) / 1000.0
        return (b.second - a.second) / seconds to (b.third - a.third) / seconds
    }
}
