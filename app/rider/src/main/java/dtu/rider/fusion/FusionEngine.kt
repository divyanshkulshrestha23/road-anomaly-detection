package dtu.rider.fusion

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Cross-modal pothole verification: camera sightings + IMU jolts + GPS.
 * Mirror of eval/fusion.py (keep thresholds and logic in sync). Plain Kotlin, no Android
 * dependencies, so it can be unit-tested off the phone.
 *
 *  - Sighting: a road frame with a pothole in the rider's path (see [inPath]) and score >= [minScore].
 *    Sightings < 1 s apart form an episode; it counts if it has >= 2 sightings or max score >= 0.45.
 *  - Jolt: |a| in g minus its median over the last ~1 s (50 samples), above [joltG], at most one per
 *    second; peak = largest value within 300 ms.
 *  - CONFIRMED_POTHOLE: a jolt between an episode's first sighting and 3 s after its last.
 *  - UNCONFIRMED_SIGHTING: an episode with no jolt in time while riding (> 3 m/s): avoided or wrong.
 *  - UNSEEN_JOLT: a jolt with no episode while riding (> 2 m/s): speed breaker, joint, missed pothole.
 *
 * Times are wall-clock milliseconds (same clock for frames, IMU and GPS).
 */
class FusionEngine(
    private val minScore: Float = 0.35f,
    private val strongScore: Float = 0.45f,
    private val episodeGapMs: Long = 1000L,
    private val joltG: Float = 0.30f,
    private val joltRefractoryMs: Long = 1000L,
    private val peakWindowMs: Long = 300L,
    private val medianSamples: Int = 50,
    private val confirmAfterMs: Long = 3000L,
    private val minSpeedSighting: Float = 3.0f,
    private val minSpeedJolt: Float = 2.0f,
    private val listener: ((Event) -> Unit)? = null,
) {
    enum class Type { CONFIRMED_POTHOLE, UNCONFIRMED_SIGHTING, UNSEEN_JOLT }

    data class Event(
        val type: Type,
        val tMs: Long,
        val lat: Double?,
        val lon: Double?,
        val peakG: Float?,
        val severity: String?,
        val sightings: Int,
        val maxScore: Float?,
        val speedMps: Float?,
    )

    data class Fix(val lat: Double, val lon: Double, val speedMps: Float?)

    private class Episode(var first: Long, var last: Long, var n: Int, var maxScore: Float, var fix: Fix?, var matched: Boolean = false, var closed: Boolean = false)
    private class PendingJolt(val tMs: Long, var peak: Float, val fix: Fix?)

    private val episodes = ArrayList<Episode>()
    private val ring = FloatArray(medianSamples)
    private var ringCount = 0
    private var ringPos = 0
    private val sortBuf = FloatArray(medianSamples)
    private var lastJoltMs = Long.MIN_VALUE / 2
    private var pending: PendingJolt? = null

    private val _events = ArrayList<Event>()
    val events: List<Event> get() = _events

    companion object {
        /** Path zone, shared with PotholeWarning: centre x in 25-75% of width, bottom below 55% of height. */
        fun inPath(left: Float, top: Float, right: Float, bottom: Float, imgW: Int, imgH: Int): Boolean {
            val cx = (left + right) / 2f / imgW
            return cx in 0.25f..0.75f && bottom / imgH > 0.55f
        }

        fun severity(peakG: Float) = when {
            peakG < 0.5f -> "mild"
            peakG < 0.8f -> "moderate"
            else -> "severe"
        }
    }

    private fun strong(e: Episode) = e.n >= 2 || e.maxScore >= strongScore

    /** Call once per road-model frame with the best in-path pothole score (or null if none). */
    fun onRoadFrame(tMs: Long, bestInPathScore: Float?, fix: Fix?) {
        closeOldEpisodes(tMs)
        val s = bestInPathScore ?: return
        if (s < minScore) return
        val e = episodes.lastOrNull()
        if (e != null && !e.closed && tMs - e.last <= episodeGapMs) {
            e.last = tMs; e.n++
            if (s > e.maxScore) e.maxScore = s
            if (fix != null) e.fix = fix
        } else {
            episodes += Episode(tMs, tMs, 1, s, fix)
        }
    }

    /** Call for every IMU sample (~50 Hz), accelerations in m/s^2. */
    fun onImu(tMs: Long, ax: Float, ay: Float, az: Float, fix: Fix?) {
        val g = sqrt(ax * ax + ay * ay + az * az) / 9.81f
        val base = if (ringCount == 0) g else median()
        push(g)
        val hp = abs(g - base)
        val p = pending
        if (p != null) {
            if (tMs - p.tMs <= peakWindowMs) {
                if (hp > p.peak) p.peak = hp
                return
            }
            finishJolt(p)
            pending = null
        }
        if (ringCount >= medianSamples / 2 && hp > joltG && tMs - lastJoltMs > joltRefractoryMs) {
            lastJoltMs = tMs
            pending = PendingJolt(tMs, hp, fix)
        }
        closeOldEpisodes(tMs)
    }

    /** Most recent confirmed pothole within [windowMs] before [nowMs], for crash context. */
    fun recentPotholeImpact(nowMs: Long, windowMs: Long = 5000L): Event? =
        _events.lastOrNull { it.type == Type.CONFIRMED_POTHOLE && nowMs - it.tMs in 0..windowMs }

    /** Flushes everything at the end of a ride. */
    fun finish(nowMs: Long) {
        pending?.let { finishJolt(it) }
        pending = null
        closeOldEpisodes(Long.MAX_VALUE / 2)
    }

    fun count(type: Type) = _events.count { it.type == type }

    private fun finishJolt(j: PendingJolt) {
        val e = episodes.firstOrNull { !it.matched && strong(it) && j.tMs >= it.first && j.tMs <= it.last + confirmAfterMs }
        if (e != null) {
            e.matched = true
            emit(Event(Type.CONFIRMED_POTHOLE, j.tMs, (j.fix ?: e.fix)?.lat, (j.fix ?: e.fix)?.lon, j.peak, severity(j.peak),
                e.n, e.maxScore, j.fix?.speedMps ?: e.fix?.speedMps))
        } else if ((j.fix?.speedMps ?: 0f) > minSpeedJolt) {
            emit(Event(Type.UNSEEN_JOLT, j.tMs, j.fix?.lat, j.fix?.lon, j.peak, severity(j.peak), 0, null, j.fix?.speedMps))
        }
    }

    /** Episodes whose confirmation window has passed without a jolt become UNCONFIRMED_SIGHTING. */
    private fun closeOldEpisodes(nowMs: Long) {
        for (e in episodes) {
            if (e.closed || e.matched || nowMs <= e.last + confirmAfterMs) continue
            // A jolt still waiting for its peak window may belong to this episode.
            val p = pending
            if (p != null && p.tMs >= e.first && p.tMs <= e.last + confirmAfterMs) continue
            e.closed = true
            if (strong(e) && (e.fix?.speedMps ?: 0f) > minSpeedSighting) {
                emit(Event(Type.UNCONFIRMED_SIGHTING, e.last, e.fix?.lat, e.fix?.lon, null, null, e.n, e.maxScore, e.fix?.speedMps))
            }
        }
        // Matched episodes are finished too.
        for (e in episodes) if (e.matched) e.closed = true
        if (episodes.size > 64) episodes.removeAll { it.closed }
    }

    private fun emit(e: Event) {
        _events += e
        listener?.invoke(e)
    }

    private fun push(v: Float) {
        ring[ringPos] = v
        ringPos = (ringPos + 1) % medianSamples
        if (ringCount < medianSamples) ringCount++
    }

    private fun median(): Float {
        System.arraycopy(ring, 0, sortBuf, 0, ringCount)
        java.util.Arrays.sort(sortBuf, 0, ringCount)
        return if (ringCount % 2 == 1) sortBuf[ringCount / 2] else (sortBuf[ringCount / 2 - 1] + sortBuf[ringCount / 2]) / 2f
    }
}
