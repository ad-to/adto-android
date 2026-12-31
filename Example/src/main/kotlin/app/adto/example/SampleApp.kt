package app.adto.example

import android.app.Application
import android.util.Log
import app.adto.Adto
import app.adto.AdtoCollection
import app.adto.AdtoConfig
import app.adto.AdtoEnvironment
import app.adto.AdtoInstall
import app.adto.AdtoLinkClick
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Starts the SDK, and keeps what came in for the screen. */
class SampleApp : Application() {
    /** Newest first. On the main thread only. */
    val notes = ArrayDeque<String>()

    /** Set while the screen is there. */
    var onNote: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.ADTO_KEY.isEmpty()) return note("No SDK key. Put one in Example/adto.properties, see README.md.")

        // Before the start: the link that opened the app and the install answer come soon after it.
        // Links from Adto.handleUrl come to this listener too, with inApp set. An app opens the screen
        // here or from handleUrl's answer, never from both.
        Adto.addLinkClickListener { note(describe(it)) }
        Adto.addInstallListener { note(describe(it)) }

        val adId = advertisingIdProvider(this)
        val config = AdtoConfig.Builder(BuildConfig.ADTO_KEY)
            .environment(AdtoEnvironment.entries.find { it.name.equals(BuildConfig.ADTO_ENVIRONMENT, ignoreCase = true) })
            // In the log, under "AdTo". A real app does this in debug builds only.
            .debugLogging(true)
            // Google does not allow the advertising id together with a lasting id of the device, so with
            // the one the device tier, which has the other, is left out.
            .advertisingIdProvider(adId)
            .collect(if (adId != null) setOf(AdtoCollection.OEM_REFERRERS, AdtoCollection.AD_ID) else null)
            // An app that asks the user first adds .enabled(false) and calls Adto.setEnabled(true) after a yes.
            .build()
        Adto.initialize(this, config)
        note(if (adId != null) "Started, with the advertising ID" else "Started")
    }

    fun note(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        Log.i("AdtoSample", text)
        notes.addFirst("$time  $text")
        if (notes.size > 100) notes.removeLast()
        onNote?.invoke()
    }

    private fun describe(install: AdtoInstall): String {
        val headline = if (install.matched) "Install from the link /${install.slug} (${install.matchSource})" else "Install without a link"
        val route = install.routing?.deepLink ?: install.deepLink
        return "$headline\nLeads to: ${route ?: "nothing"}\n$install"
    }
}

/** A link and where the app would go with it. */
fun describe(click: AdtoLinkClick): String {
    // What the shared address says comes before what the link itself says.
    val route = click.clickParams?.deepLink ?: click.linkResolution?.deepLinkPath
    return "Link /${click.slug}\nLeads to: ${route ?: "nothing"}\n$click"
}
