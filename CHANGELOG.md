# Changelog

All notable changes to the AdTo Android SDK are listed here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

The first version will be 1.0.0-beta.1. Nothing is published yet.

### Added

- The Gradle project, the device reads shared with the Flutter and React Native SDKs, and the R8
  rules for the Samsung and Xiaomi referrer libraries.
- The public API of `Adto`, for Kotlin and Java. It keeps the order of the calls but sends and saves
  nothing yet.
- More device reads: hardware, language, screen, display settings, carrier, the app's certificate,
  Meta's referrer and the verified link domains.
- Inside the library: signed requests, the server's clock, the app's settings with their cache, reading
  AdTo links, and safe writes to the SDK's folder. Nothing sends yet.
- The `INTERNET` permission in the library's manifest.
