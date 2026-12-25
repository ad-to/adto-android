# Changelog

All notable changes to the AdTo Android SDK are listed here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

The first version will be 1.0.0-beta.1. Nothing is published yet.

### Added

- The Gradle project, the device reads shared with the Flutter and React Native SDKs, and the R8
  rules for the Samsung and Xiaomi referrer libraries.
- The public API of `Adto`, for Kotlin and Java. `setEnabled`, `isEnabled`, `flush`,
  `currentInstall` and the install listeners work; the other calls keep their order but do nothing yet.
- More device reads: hardware, language, screen, display settings, carrier, the app's certificate,
  Meta's referrer and the verified link domains.
- Inside the library: signed requests, the server's clock, the app's settings with their cache, reading
  AdTo links, and safe writes to the SDK's folder.
- The saved choice about collection, in the same files as the Flutter SDK. A choice that cannot be
  read counts as a no until it can be read or the app answers again.
- `setEnabled(false)` stops what runs, deletes the stored events and forgets the customer, and reports
  an error when that could not be saved.
- The queue of events on the phone, which outlives the app's process, and its sender.
- The SDK sees when the app is on the screen. Without a screen it registers and reports nothing new.
- The registration of the install. It is tried again without counting the install twice, also after a
  restart, and an install that the server lost is registered again. Install listeners and
  `currentInstall` get the verdict.
- A ping once a day, only when the app lets the SDK collect the device tier.
- The `INTERNET` permission in the library's manifest.
