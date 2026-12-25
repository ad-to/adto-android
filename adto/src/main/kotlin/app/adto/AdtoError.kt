package app.adto

/** Why a call to AdTo failed. [message] names no id of the user or the phone, so it can go to a crash reporter. */
public class AdtoError internal constructor(
    public val type: Type,
    override val message: String,
    /** The HTTP status, for [Type.API], and when AdTo's answer could not be read. */
    public val statusCode: Int? = null,
    /** The server's name for the reason, such as `rate_limited`, for [Type.API]. */
    public val code: String? = null,
    /** The server's id of the request, when it answered. Quote it when you report a problem. */
    public val requestId: String? = null,
    /** Every field of the server's error, and `retry_after_ms` when it asked for a pause. */
    public val details: Map<String, Any?>? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** Later versions may add values: have an `else` in a `when`, and a `default` in a `switch`. */
    public enum class Type {
        /** The server refused the request. */
        API,

        /** The server could not be reached, or did not answer in time. */
        NETWORK,

        /** The SDK has not started, could not save a choice, or was given a link whose data it cannot send. */
        CONFIGURATION,

        /** A link could not be read. */
        LINK_RESOLUTION,

        UNKNOWN,
    }

    override fun toString(): String = buildString {
        append("AdtoError: ").append(message)
        if (statusCode != null) append(" (status ").append(statusCode).append(code?.let { ", $it" } ?: "").append(")")
        if (requestId != null) append(" [request ").append(requestId).append("]")
    }
}
