package app.freebudsfinder.bluetooth

import kotlin.math.roundToInt

internal enum class ScanMode(val title: String, val staleAfterMs: Long) {
    BLE("低功耗蓝牙", 7_000), CLASSIC("经典蓝牙", 20_000),
}

internal enum class SignalTrend { NEED_SAMPLES, STEADY, STRONGER, WEAKER }

internal data class SignalReading(val dbm: Int, val trend: SignalTrend) {
    val strength: Int get() = (dbm + 95).coerceIn(0, 50) * 2
}

internal class SignalTracker(private val staleAfterMs: Long) {
    private val recent = ArrayDeque<Int>()
    private var lastTime: Long? = null
    private var smoothed = 0.0
    private var reference = 0.0
    private var trend = SignalTrend.NEED_SAMPLES

    fun add(raw: Int, time: Long): SignalReading? {
        if (raw !in -110..-10) return current(time)
        if (lastTime?.let { time < it } == true) return current(checkNotNull(lastTime))
        if (lastTime?.let { time - it >= staleAfterMs } != false) {
            recent.clear()
            smoothed = raw.toDouble()
            reference = smoothed
        }
        lastTime = time
        if (recent.size == 5) recent.removeFirst()
        recent.addLast(raw)
        val sorted = recent.sorted()
        val center = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
        smoothed = 0.45 * center + 0.55 * smoothed
        val delta = smoothed - reference
        trend = when {
            recent.size < 3 -> SignalTrend.NEED_SAMPLES
            delta >= 4.0 -> SignalTrend.STRONGER
            delta <= -4.0 -> SignalTrend.WEAKER
            else -> SignalTrend.STEADY
        }
        reference += (smoothed - reference) * 0.18
        return current(time)
    }

    fun current(time: Long): SignalReading? =
        if (lastTime?.let { time - it in 0 until staleAfterMs } == true) SignalReading(smoothed.roundToInt(), trend) else null
}
