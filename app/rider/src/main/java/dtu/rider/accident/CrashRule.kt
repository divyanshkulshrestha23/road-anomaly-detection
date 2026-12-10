package dtu.rider.accident

import kotlin.math.acos
import kotlin.math.sqrt

/**
 * The crash rule (docs/decisions.md #3, #33), in plain Kotlin so it can be tested off the phone and
 * kept identical to eval/analyze_ride.py. An impact alone never triggers an alert:
 *
 *   IDLE --(peak |a| > impactG)--> IMPACT
 *   IMPACT: within [evalWindowMs], require ALL of
 *     tilt   : gravity direction moved > [tiltDeg] away from where it was just BEFORE the impact
 *              (average of the 2.0 s .. 0.3 s before), held for [tiltHoldMs]. Works for any mounting.
 *     speed  : GPS speed was >= [minSpeedBeforeMps] in the 5 s before, now <= [maxSpeedAfterMps]
 *              (skipped in [testMode], so crashes can be demonstrated safely while standing still).
 *              Only GPS fixes with accuracy <= [maxGpsAccuracyM] count: indoors, fixes 34-104 m off
 *              reported speeds up to 38 km/h and made phone drops look like crashes at speed.
 *     still  : >= [stillMs] after the impact, |a| std-dev < [stillStd] over the last [stillMs]
 *   -> CONFIRMING (countdown [confirmMs], rider can cancel) -> ALERT
 *
 * Every impact ends in exactly one [Evaluation] (countdown started, or no alert and why), which the
 * app writes to crash_log.csv. Times are wall-clock milliseconds; accelerations in m/s^2.
 */
class CrashRule(
    private val impactG: Float = 2.0f,
    private val tiltDeg: Float = 50f,
    private val tiltHoldMs: Long = 1000L,
    private val minSpeedBeforeMps: Float = 4.2f,   // ~15 km/h
    private val maxSpeedAfterMps: Float = 1.5f,    // ~5 km/h
    private val stillStd: Float = 0.6f,            // m/s^2
    private val stillMs: Long = 3000L,
    private val evalWindowMs: Long = 10_000L,
    val confirmMs: Long = 20_000L,
    private val refFromMs: Long = 2000L,
    private val refToMs: Long = 300L,
    private val maxGpsAccuracyM: Float = 25f,     // speeds from worse fixes are ignored (indoors: fake 15-38 km/h at 34-104 m)
    var testMode: Boolean = false,
    private val listener: (State, String) -> Unit = { _, _ -> },
    private val onEvaluation: (Evaluation) -> Unit = {},
) {
    enum class State { IDLE, IMPACT, CONFIRMING, ALERT }

    data class Evaluation(
        val impactMs: Long, val peakG: Float, val maxTiltDeg: Float, val tiltOk: Boolean,
        val speedBeforeMps: Float, val speedNowMps: Float?, val speedOk: Boolean, val speedSkipped: Boolean,
        val stillStd: Float?, val stillOk: Boolean, val refOk: Boolean, val testMode: Boolean, val outcome: String,
    )

    var state = State.IDLE; private set

    private val g = FloatArray(3)
    private var gInit = false
    private val gHist = ArrayDeque<Pair<Long, FloatArray>>()      // low-passed gravity, last ~3 s
    private val mags = ArrayDeque<Pair<Long, Float>>()            // |a| for stillness
    private val speeds = ArrayDeque<Pair<Long, Float>>()

    // Current impact
    private var impactMs = 0L
    private var peakG = 0f
    private var ref: FloatArray? = null
    private var refOk = false
    private var speedBefore = 0f
    private var tiltSinceMs = -1L
    private var tiltOk = false
    private var maxTilt = 0f
    private var lastStd: Float? = null
    private var confirmStartMs = 0L

    /** True once ~1 s of motion data is in, i.e. a "before" reference exists for an impact. Safe to read from any thread. */
    @Volatile var ready = false; private set

    fun onGps(tMs: Long, speedMps: Float?, accuracyM: Float? = null) {
        if (speedMps == null || speedMps.isNaN()) return
        if (accuracyM != null && accuracyM > maxGpsAccuracyM) return
        speeds.addLast(tMs to speedMps)
        while (speeds.isNotEmpty() && tMs - speeds.first().first > 15_000) speeds.removeFirst()
    }

    /** [peakMag]: largest |a| among raw samples since the previous call (catches short impact spikes). */
    fun onImu(tMs: Long, ax: Float, ay: Float, az: Float, peakMag: Float = sqrt(ax * ax + ay * ay + az * az)) {
        if (!gInit) { g[0] = ax; g[1] = ay; g[2] = az; gInit = true }
        val a = 0.9f
        g[0] = a * g[0] + (1 - a) * ax; g[1] = a * g[1] + (1 - a) * ay; g[2] = a * g[2] + (1 - a) * az
        gHist.addLast(tMs to g.copyOf())
        while (gHist.isNotEmpty() && tMs - gHist.first().first > 3000) gHist.removeFirst()
        if (!ready && tMs - gHist.first().first >= 1000L) ready = true

        val mag = sqrt(ax * ax + ay * ay + az * az)
        mags.addLast(tMs to mag)
        while (mags.isNotEmpty() && tMs - mags.first().first > stillMs) mags.removeFirst()
        val peak = maxOf(peakMag, mag) / GRAVITY

        when (state) {
            State.IDLE -> if (peak > impactG) startImpact(tMs, peak)
            State.IMPACT -> evaluate(tMs, peak)
            State.CONFIRMING -> if (tMs - confirmStartMs >= confirmMs) {
                state = State.ALERT
                listener(state, "Emergency alert")
            }
            State.ALERT -> Unit
        }
    }

    fun cancel(): Boolean {
        if (state != State.CONFIRMING) return false
        state = State.IDLE
        listener(state, "Cancelled by rider")
        return true
    }

    /** After an ALERT has been handled, go back to watching (e.g. a second test in the same ride). */
    fun reset() { state = State.IDLE }

    private fun startImpact(tMs: Long, peak: Float) {
        state = State.IMPACT
        impactMs = tMs; peakG = peak; tiltSinceMs = -1L; tiltOk = false; maxTilt = 0f; lastStd = null
        val before = gHist.filter { tMs - it.first in refToMs..refFromMs }
        refOk = before.isNotEmpty()
        val src = before.ifEmpty { gHist.filter { tMs - it.first >= 0 }.take(1) }   // start of ride: oldest we have
        ref = if (src.isEmpty()) g.copyOf() else FloatArray(3) { i -> src.sumOf { it.second[i].toDouble() }.toFloat() / src.size }
        speedBefore = speeds.filter { tMs - it.first <= 5_000 }.maxOfOrNull { it.second } ?: 0f
        listener(state, "Impact %.1f g".format(peak))
    }

    private fun evaluate(tMs: Long, peak: Float) {
        if (peak > peakG) peakG = peak
        val tilt = angle(g, ref ?: g)
        if (tilt > maxTilt) maxTilt = tilt
        if (tilt > tiltDeg) {
            if (tiltSinceMs < 0) tiltSinceMs = tMs
            if (tMs - tiltSinceMs >= tiltHoldMs) tiltOk = true
        } else tiltSinceMs = -1L

        val speedNow = speeds.lastOrNull()?.second
        val speedOk = testMode || (speedBefore >= minSpeedBeforeMps && speedNow != null && speedNow <= maxSpeedAfterMps)
        var stillOk = false
        if (tMs - impactMs >= stillMs) {
            val s = std(mags.map { it.second })
            lastStd = s
            stillOk = s < stillStd
        }
        if (tiltOk && speedOk && stillOk) {
            state = State.CONFIRMING; confirmStartMs = tMs
            onEvaluation(evaluation(speedNow, speedOk, true, "countdown started"))
            listener(state, "Crash suspected. Tap to cancel (${confirmMs / 1000}s)")
        } else if (tMs - impactMs > evalWindowMs) {
            state = State.IDLE
            val why = listOfNotNull(if (!tiltOk) "tilt" else null, if (!speedOk) "speed" else null, if (!stillOk) "still" else null)
            onEvaluation(evaluation(speedNow, speedOk, stillOk, "no alert: failed " + why.joinToString("+")))
            listener(state, "Impact without crash signs (tilt=$tiltOk speed=$speedOk still=$stillOk)")
        }
    }

    private fun evaluation(speedNow: Float?, speedOk: Boolean, stillOk: Boolean, outcome: String) = Evaluation(
        impactMs, peakG, maxTilt, tiltOk, speedBefore, speedNow, speedOk, testMode, lastStd, stillOk, refOk, testMode, outcome)

    companion object {
        const val GRAVITY = 9.81f

        fun angle(u: FloatArray, v: FloatArray): Float {
            val dot = u[0] * v[0] + u[1] * v[1] + u[2] * v[2]
            val n = sqrt(u[0] * u[0] + u[1] * u[1] + u[2] * u[2]) * sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (n == 0f) return 0f
            return Math.toDegrees(acos((dot / n).coerceIn(-1f, 1f)).toDouble()).toFloat()
        }

        fun std(xs: List<Float>): Float {
            if (xs.size < 2) return Float.MAX_VALUE
            val m = xs.average().toFloat()
            return sqrt(xs.sumOf { ((it - m) * (it - m)).toDouble() }.toFloat() / (xs.size - 1))
        }
    }
}
