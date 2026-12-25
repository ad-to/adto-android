package app.adto.internal

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Proves that a request comes from an app with [apiKey], and when:
 * HMAC-SHA256 of `<seconds>.<SHA-256 of the body in hex>`. The server refuses a
 * time that is more than half an hour off, so [nowMs] is on its clock. Without
 * a body, sign an empty one.
 */
internal fun signatureHeaders(apiKey: String, body: ByteArray, nowMs: Long): List<Pair<String, String>> {
    val seconds = Math.floorDiv(nowMs, 1000L).toString()
    val bodyHash = MessageDigest.getInstance("SHA-256").digest(body).toHex()
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(apiKey.toByteArray(), algorithm)) }
    return listOf(
        "x-adto-timestamp" to seconds,
        "x-adto-signature" to "v1=" + mac.doFinal("$seconds.$bodyHash".toByteArray()).toHex(),
    )
}

internal fun ByteArray.toHex(): String = buildString(size * 2) {
    for (byte in this@toHex) {
        val value = byte.toInt() and 0xff
        append(HEX[value shr 4]).append(HEX[value and 0xf])
    }
}

private const val HEX = "0123456789abcdef"
