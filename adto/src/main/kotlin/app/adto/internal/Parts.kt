package app.adto.internal

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.adto.AdtoConfig
import app.adto.device.AndroidDevice
import app.adto.device.Device
import java.util.TimeZone
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** What one started SDK stands on: the real phone, or a test's. */
internal class Parts(
    val device: Device,
    val clock: Clock,
    val log: Logger,
    val storage: Storage,
    val transport: HttpTransport,
    /** Runs one task at a time, in order. */
    val lineDispatcher: CoroutineDispatcher,
    /** Where jobs run, and where the app's own coroutines are resumed. */
    val jobDispatcher: CoroutineDispatcher,
    val wiring: Wiring = Wiring(),
)

/** The parts of a real app. */
internal fun androidParts(context: Context, config: AdtoConfig): Parts {
    val device = AndroidDevice(context)
    return Parts(
        device = device,
        clock = AndroidClock,
        log = AndroidLogger(config.debugLogging),
        storage = FileStorage(device::stateFolder),
        transport = UrlConnectionTransport(),
        lineDispatcher = DispatcherLine.thread(),
        jobDispatcher = Dispatchers.IO,
    )
}

internal object AndroidClock : Clock {
    override fun wallMs(): Long = System.currentTimeMillis()

    // Goes on while the phone sleeps.
    override fun monoMs(): Long = SystemClock.elapsedRealtime()

    override fun utcOffsetMin(): Int = TimeZone.getDefault().getOffset(wallMs()) / 60_000
}

internal class AndroidLogger(private val debugLogging: Boolean) : Logger {
    override fun debug(text: () -> String) {
        if (debugLogging) Log.d(TAG, text())
    }

    override fun warn(text: String) {
        Log.w(TAG, text)
    }

    private companion object {
        const val TAG = "AdTo"
    }
}

/** The app's main thread. */
internal object MainThread : Executor {
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun execute(task: Runnable) {
        handler.post(task)
    }
}

/** Runs [task] on the main thread when nothing else waits there. From any thread. */
internal fun whenMainIsIdle(task: () -> Unit) = MainThread.execute {
    // Added there: a quiet main thread does not notice what another thread adds.
    Looper.myQueue().addIdleHandler {
        task()
        false
    }
}
