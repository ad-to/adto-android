package app.adto.testing

import app.adto.internal.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler

/** Moves with the test's own time. Starts at 2026-12-25 10:00 UTC. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FakeClock(private val scheduler: TestCoroutineScheduler) : Clock {
    /** The user set the phone's clock: [wallMs] jumps, [monoMs] does not. */
    var wallShiftMs = 0L
    var offsetMin = 180

    /** The phone slept this long: its clocks went on, but no timer did. */
    var sleptMs = 0L

    override fun wallMs() = START_MS + wallShiftMs + sleptMs + scheduler.currentTime

    // Not the same start, so that nobody can mix the two up.
    override fun monoMs() = 1_000_000 + sleptMs + scheduler.currentTime

    override fun utcOffsetMin() = offsetMin

    companion object {
        const val START_MS = 1_798_192_800_000
    }
}
