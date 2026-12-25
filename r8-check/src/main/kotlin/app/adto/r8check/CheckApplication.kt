package app.adto.r8check

import android.app.Application
import app.adto.Adto
import app.adto.AdtoConfig

/** Starts the SDK, so R8 treats the referrer readers as code the app needs. */
class CheckApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Adto.initialize(this, AdtoConfig.Builder("check").build())
    }
}
