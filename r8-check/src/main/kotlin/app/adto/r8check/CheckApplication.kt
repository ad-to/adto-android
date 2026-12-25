package app.adto.r8check

import android.app.Application
import app.adto.core.AdtoDevice
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Uses the referrer readers, so R8 treats them as code the app needs. */
class CheckApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        thread { AdtoDevice.installReferrers(this, Executors.newCachedThreadPool(), null, null) }
    }
}
