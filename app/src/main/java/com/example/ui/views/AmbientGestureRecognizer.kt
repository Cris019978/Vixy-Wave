package com.example.ui.views

import com.example.data.preferences.AmbientCustomGesture
import com.example.data.preferences.AmbientGestureSensitivity
import com.example.data.preferences.AmbientPoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight 16-point geometric gesture normalizer and matcher for Ambient Mode custom gestures.
 * Resamples strokes into quantized [0..100] coordinates so saved gestures take only a few dozen bytes
 * in compact cache storage while keeping directional + spatial matching accurate.
 */
object AmbientGestureRecognizer {

    const val SAMPLE_COUNT = 16
    private const val NORM_MAX = 100f

    data class MatchResult(
        val gesture: AmbientCustomGesture,
        val confidence: Float,
        val score: Float
    )

    fun resampleAndNormalize(rawPoints: List<AmbientPoint>): List<AmbientPoint> {
        if (rawPoints.size < 2) return emptyList()
        val totalLen = pathLength(rawPoints)
        if (totalLen < 12f) return emptyList()

        val resampled = resample(rawPoints, SAMPLE_COUNT)
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (pt in resampled) {
            minX = min(minX, pt.x)
            maxX = max(maxX, pt.x)
            minY = min(minY, pt.y)
            maxY = max(maxY, pt.y)
        }
        val span = max(maxX - minX, maxY - minY).coerceAtLeast(1e-3f)
        val w = maxX - minX
        val h = maxY - minY
        val offsetX = (span - w) * 0.5f
        val offsetY = (span - h) * 0.5f

        return resampled.map { pt ->
            AmbientPoint(
                x = (((pt.x - minX) + offsetX) / span) * NORM_MAX,
                y = (((pt.y - minY) + offsetY) / span) * NORM_MAX
            )
        }
    }

    fun matchBestGesture(
        rawStroke: List<AmbientPoint>,
        candidates: List<AmbientCustomGesture>,
        sensitivity: AmbientGestureSensitivity = AmbientGestureSensitivity.NORMAL
    ): MatchResult? {
        val enabled = candidates.filter { it.enabled && it.points.size >= 4 }
        if (enabled.isEmpty()) return null
        val probe = resampleAndNormalize(rawStroke)
        if (probe.size < SAMPLE_COUNT) return null

        var bestMatch: MatchResult? = null
        for (candidate in enabled) {
            val template = if (candidate.points.size == SAMPLE_COUNT) {
                candidate.points
            } else {
                resample(candidate.points, SAMPLE_COUNT)
            }
            val score = similarityScore(probe, template)
            if (score >= sensitivity.matchThreshold && (bestMatch == null || score > bestMatch.score)) {
                bestMatch = MatchResult(
                    gesture = candidate,
                    confidence = score.coerceIn(0f, 1f),
                    score = score
                )
            }
        }
        return bestMatch
    }

    internal fun similarityScore(a: List<AmbientPoint>, b: List<AmbientPoint>): Float {
        if (a.size != b.size || a.size < 4) return 0f

        var distSum = 0f
        var dirSimSum = 0f
        val segCount = a.size - 1
        for (i in a.indices) {
            distSum += hypot(a[i].x - b[i].x, a[i].y - b[i].y)
            if (i < segCount) {
                val ax = a[i + 1].x - a[i].x
                val ay = a[i + 1].y - a[i].y
                val bx = b[i + 1].x - b[i].x
                val by = b[i + 1].y - b[i].y
                val magA = hypot(ax, ay)
                val magB = hypot(bx, by)
                if (magA > 0.5f && magB > 0.5f) {
                    val cos = ((ax * bx + ay * by) / (magA * magB)).coerceIn(-1f, 1f)
                    dirSimSum += (cos + 1f) * 0.5f
                } else {
                    dirSimSum += 0.5f
                }
            }
        }

        val avgDist = distSum / a.size.toFloat()
        // Max diagonal on 100x100 square is ~141.4; strong match avgDist < 18
        val spatialScore = (1f - (avgDist / 48f)).coerceIn(0f, 1f)
        val directionScore = (dirSimSum / segCount.toFloat()).coerceIn(0f, 1f)

        // Penalize large start-to-end vs shape mismatch
        val startEndA = hypot(a.last().x - a.first().x, a.last().y - a.first().y)
        val startEndB = hypot(b.last().x - b.first().x, b.last().y - b.first().y)
        val closureDiff = abs(startEndA - startEndB) / 141.42f
        val closurePenalty = (closureDiff * 0.18f).coerceIn(0f, 0.18f)

        return (spatialScore * 0.62f + directionScore * 0.38f - closurePenalty).coerceIn(0f, 1f)
    }

    private fun pathLength(points: List<AmbientPoint>): Float {
        var total = 0f
        for (i in 1 until points.size) {
            total += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        return total
    }

    private fun resample(points: List<AmbientPoint>, n: Int): List<AmbientPoint> {
        if (points.size < 2 || n < 2) return points
        val total = pathLength(points).coerceAtLeast(1e-3f)
        val step = total / (n - 1).toFloat()
        val working = points.toMutableList()
        val result = mutableListOf(working.first())
        var accumulated = 0f
        var i = 1
        while (i < working.size) {
            val p0 = working[i - 1]
            val p1 = working[i]
            val seg = hypot(p1.x - p0.x, p1.y - p0.y)
            if (accumulated + seg >= step && seg > 1e-4f) {
                val t = (step - accumulated) / seg
                val nx = p0.x + t * (p1.x - p0.x)
                val ny = p0.y + t * (p1.y - p0.y)
                val newPt = AmbientPoint(nx, ny)
                result.add(newPt)
                working.add(i, newPt)
                accumulated = 0f
            } else {
                accumulated += seg
            }
            i++
        }
        while (result.size < n) {
            result.add(points.last())
        }
        return result.take(n)
    }
}
