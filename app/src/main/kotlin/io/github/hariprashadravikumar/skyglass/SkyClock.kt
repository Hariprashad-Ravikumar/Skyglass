package io.github.hariprashadravikumar.skyglass

/**
 * Simulated time. Runs at [rate] times real time from an anchor, so time travel and
 * fast-forward are both just a change of anchor and rate.
 */
class SkyClock(private val realTime: () -> Long = System::currentTimeMillis) {
    private var anchorReal = realTime()
    private var anchorSim = anchorReal
    var rate = 1.0
        private set

    fun now(): Long = anchorSim + ((realTime() - anchorReal) * rate).toLong()

    fun setRate(r: Double) {
        val t = now()
        anchorReal = realTime(); anchorSim = t; rate = r
    }

    fun setTime(millis: Long) {
        anchorReal = realTime(); anchorSim = millis
    }

    fun shift(deltaMillis: Long) = setTime(now() + deltaMillis)

    fun resetToNow() {
        anchorReal = realTime(); anchorSim = anchorReal; rate = 1.0
    }

    /** True when showing the real present at normal speed. */
    val isLive: Boolean get() = rate == 1.0 && kotlin.math.abs(now() - realTime()) < 5_000

    /** True when the sky moves fast enough that every frame needs a new snapshot. */
    val isFast: Boolean get() = kotlin.math.abs(rate) > 5.0
}
