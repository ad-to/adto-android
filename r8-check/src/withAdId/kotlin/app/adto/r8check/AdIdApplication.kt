package app.adto.r8check

import android.app.Application
import app.adto.Adto
import app.adto.AdtoConfig
import app.adto.adid.AdtoAdId

/** As [CheckApplication], with the advertising id. */
class AdIdApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Adto.initialize(this, AdtoConfig.Builder("check").advertisingIdProvider(AdtoAdId.provider(this)).build())
    }
}
