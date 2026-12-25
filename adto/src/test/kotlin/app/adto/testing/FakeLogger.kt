package app.adto.testing

import app.adto.internal.Logger
import java.util.concurrent.CopyOnWriteArrayList

internal class FakeLogger : Logger {
    val warnings = CopyOnWriteArrayList<String>()
    val debugged = CopyOnWriteArrayList<String>()

    override fun debug(text: () -> String) {
        debugged += text()
    }

    override fun warn(text: String) {
        warnings += text
    }
}
