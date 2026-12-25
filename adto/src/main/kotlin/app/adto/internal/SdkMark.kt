package app.adto.internal

/**
 * Where the first AdTo SDK of a process leaves its name. Every AdTo SDK for
 * Android uses this one, whatever language it is written in, so it never changes.
 */
internal const val SDK_MARK = "app.adto.sdk"

/**
 * Leaves the mark of [identity], unless there is one. The mark of another SDK, or
 * null: an app must have only one, because they share their files, and each would
 * register the install and count for itself. An SDK on top of this one is no
 * other: both have the same [identity]. It looks and writes in one step, so of
 * two that start at the same moment only one finds none.
 */
internal fun otherSdk(identity: String): String? =
    System.getProperties().putIfAbsent(SDK_MARK, identity)?.toString().takeIf { it != identity }
