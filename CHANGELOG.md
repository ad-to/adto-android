# Changelog

All notable changes to the AdTo Android SDK are listed here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- `app.adto:adto-android-adid`, a second library for apps that want Google's advertising ID. Give its
  `AdtoAdId.provider(context)` to `AdtoConfig.Builder.advertisingIdProvider`, and the registration of the install
  carries the ID, or only that the user limited it. The library brings the permission `AD_ID`, which has to be
  declared in the Play Console, and apps for children must not add it. The SDK itself still has neither.
- `AdtoCollection.AD_ID`. A `collect` set without it sends no advertising ID, also with a provider. Google does not
  allow the ID together with `ANDROID_ID`, which is in `AdtoCollection.DEVICE_TIER`: leave that one out.

## [1.0.0-beta.2] - 2026-12-31

### Fixed

- **A store referrer sent after the registration could be lost.** An answer that named a request
  but no install, such as that of a gateway on the way, counted as AdTo's. The referrer is now sent again
  at a later start of the app. The limit is as before: five later starts.
- An answer with an empty install id no longer counts as a registration. The next start of the app
  registers the install again, and it is still counted once.
- An answer in JSON that is not AdTo's, such as that of a gateway on the way, no longer counts as the daily
  ping. The next start sends it again.

## [1.0.0-beta.1] - 2026-12-26

The first version. It was tried against the live AdTo server on an emulator and on
a real phone with Android 13, and not yet with an install from a store.

### Added

- The Gradle project, the device reads shared with the Flutter and React Native SDKs, and the R8
  rules for the Samsung and Xiaomi referrer libraries.
- The public API of `Adto`, for Kotlin and Java.
- More device reads: hardware, language, screen, display settings, carrier, the app's certificate,
  Meta's referrer and the verified link domains.
- Inside the library: signed requests, the server's clock, the app's settings with their cache, reading
  AdTo links, and safe writes to the SDK's folder.
- The saved choice about collection, in the same files as the Flutter SDK. A choice that cannot be
  read counts as a no until it can be read or the app answers again.
- `setEnabled(false)` stops what runs, deletes the stored events and forgets the customer, and reports
  an error when that could not be saved. While the app keeps running, that is tried again when
  the user comes back to it.
- The queue of events on the phone, which outlives the app's process, and its sender.
- `identify`, `logout`, `trackEvent`, `trackConversion` and `trackScreenView`, with the same events as the
  Flutter SDK. A repeated `identify` with the same values sends nothing. While the app has not chosen
  about collection, a repeat is left out as long as the event before it waits. The first one after the
  choice is sent again, because the one that waited may be too old.
- Null from an app in Java never throws. A call that needs the value does nothing, and says so if it
  has an answer. `identify` without a customer id signs nobody out.
- The SDK sees when the app is on the screen. Without a screen it registers and reports nothing new.
- The registration of the install. It is tried again without counting the install twice, also after a
  restart, and an install that the server lost is registered again. Install listeners and
  `currentInstall` get the verdict.
- The install referrers of Google Play, Huawei, Samsung, Xiaomi and vivo go with the registration. It waits
  for them for `installReferrerTimeoutMs`, a minute at most. A referrer that comes later is sent once, and
  a store that has not answered is asked again at five later starts.
- A ping once a day, only when the app lets the SDK collect the device tier.
- The links that open the app: `linkClicks`, `addLinkClickListener`, `getInitialLink`, `onNewIntent` and
  `handleUrl` give them to the app, in the order they came, with what AdTo knows about them.
- The reports of those links, as in the Flutter SDK: a click and an open, or only an open for a link inside
  the app. Later events name the last link that is live.
- `createLink`, `createReferralLink` and `resolveLink`. A link whose data is too large or cannot be read is
  an error: no part of it is left out.
- `getAttributionData`: the server's answer about the install, from memory or asked for again.
- `diagnostics()`: what is wrong with the start, the key, the package and the link domains. It sends
  nothing.
- A second AdTo SDK in the same app does not start, and says so in the log and in `diagnostics()`. The
  published Flutter and React Native SDKs are not recognised yet.
- The `INTERNET` permission in the library's manifest.
