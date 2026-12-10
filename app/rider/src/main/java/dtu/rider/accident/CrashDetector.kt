package dtu.rider.accident

import dtu.rider.sensors.SensorLogger

/**
 * Connects the phone's sensors to [CrashRule] (the rule itself lives there, in plain Kotlin).
 * Sensor and GPS callbacks arrive on the main thread, so the listener runs on the main thread too.
 */
class CrashDetector(
    listener: (CrashRule.State, String) -> Unit,
    onEvaluation: (CrashRule.Evaluation) -> Unit = {},
    testMode: Boolean = false,
) : SensorLogger.Listener {
    val rule = CrashRule(testMode = testMode, listener = listener, onEvaluation = onEvaluation)
    val state get() = rule.state
    val ready get() = rule.ready
    val confirmMs get() = rule.confirmMs

    override fun onImu(tNs: Long, ax: Float, ay: Float, az: Float, gx: Float, gy: Float, gz: Float, peakMag: Float) =
        rule.onImu(System.currentTimeMillis(), ax, ay, az, peakMag)

    override fun onGps(tMs: Long, lat: Double, lon: Double, speedMps: Float?, accuracyM: Float?) =
        rule.onGps(System.currentTimeMillis(), speedMps, accuracyM)

    fun cancel() = rule.cancel()
    fun reset() = rule.reset()
}
