package app.adto

import app.adto.internal.describe

/** What [Adto.diagnostics] found. */
public class AdtoDiagnostics internal constructor(
    /** Why the SDK did not start, or not as it should. */
    public val startErrors: List<String>,
    /** Where the app's set-up does not match the dashboard. */
    public val warnings: List<String>,
) {
    public val isOk: Boolean get() = startErrors.isEmpty() && warnings.isEmpty()

    private fun fields() = listOf(
        "startErrors" to startErrors,
        "warnings" to warnings,
    )

    override fun equals(other: Any?): Boolean = other is AdtoDiagnostics && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoDiagnostics", fields())
}
