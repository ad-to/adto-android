package app.adto.internal

/**
 * The code that fills each slot: replace a default here when its code exists.
 * Core makes each of them once, on the line, when it first needs it.
 */
internal class Wiring(
    val install: (Core) -> InstallSlot = { InstallRegistrar(it) },
    val claims: (Core) -> ClaimsSlot = { LateClaims(it) },
    val links: (Core) -> LinkSlot = { LinkPipeline(it) },
    val telemetry: (Core) -> TelemetrySlot = { Telemetry(it) },
    val reports: (Core) -> ReportsSlot = { Reports(it) },
    /** Beside the line, so it gets no Core. */
    val linkEntry: (Line, Parts) -> LinkEntrySlot = ::LinkEntry,
)
