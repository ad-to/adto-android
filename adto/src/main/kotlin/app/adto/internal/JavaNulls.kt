package app.adto.internal

import app.adto.AdtoError

/**
 * [value], or null when an app gave null all the same: Java can, and so can
 * Kotlin with a value it got from Java. The library is built without the checks
 * that Kotlin has for this, because they throw into the app.
 */
internal fun <T : Any> orNull(value: T): T? = value

/** [command], or an error when one of the [needed] values is null. */
internal fun <T> unlessNull(vararg needed: Any?, command: (Core, Reply<T>) -> Unit): (Core, Reply<T>) -> Unit = { core, reply ->
    if (null in needed) {
        reply.failure(AdtoError(AdtoError.Type.UNKNOWN, "Adto was called with null where a value is needed"))
    } else {
        command(core, reply)
    }
}
