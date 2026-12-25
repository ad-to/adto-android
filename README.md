# AdTo for Android

The native Android SDK for [AdTo](https://adto.app), written in Kotlin.

**Not ready to use.** Nothing is published, and there is no public API yet. This repository holds
the base that the SDK is built on. If your app is written in Flutter or React Native, use
[flutter_adto](https://github.com/ad-to/flutter_adto) or
[react-native-adto](https://github.com/ad-to/react-native-adto).

## What works now

- Reading the phone, inside the library: the app's version and install times, the device id, how the
  app was opened, the connection type, the clipboard, and the install referrers of Google Play,
  Huawei, Samsung, Xiaomi and vivo. Google Play, Samsung and Xiaomi are tested against fake stores.
  No store has been tried on a phone yet.
- The R8 rules that keep the Samsung and Xiaomi referrer libraries working in a release build.

Links, installs, events and consent are not there yet.

## What it will need

- Android 7.0 (API 24) or later.
- An app built with Kotlin 2.1 or later, or with Java 11 or later.
- `compileSdk` 30 or later.

It brings Kotlin coroutines and Google's install referrer library, and nothing else. It never asks
for the advertising id permission and does not start by itself.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
