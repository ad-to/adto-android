package app.adto.example

import android.content.Context
import app.adto.AdtoAdvertisingIdProvider
import app.adto.adid.AdtoAdId

/** The app was built with `adId=true`. */
fun advertisingIdProvider(context: Context): AdtoAdvertisingIdProvider? = AdtoAdId.provider(context)
