package app.adto.testing

import app.adto.internal.Json
import app.adto.internal.asObject

/** The files that every AdTo SDK has a copy of. */
internal object Fixtures {
    val wireNames = listOf(
        "attribution", "attribution-network", "error", "install-verdict-matched", "install-verdict-organic",
        "link", "link-page", "resolution", "sdk-config", "temp-link",
    )

    fun text(path: String) = javaClass.getResourceAsStream("/fixtures/$path")!!.use { it.readBytes().toString(Charsets.UTF_8) }

    /** An answer of the server, as text. */
    fun wire(name: String) = text("wire/$name.json")

    /** The same, without the note about where it comes from. */
    fun wireObject(name: String): Map<String, Any?> = Json.read(wire(name)).asObject()!! - "\$source"
}
