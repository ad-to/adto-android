# AdTo for Android

The native Android SDK for [AdTo](https://adto.app), written in Kotlin.

**Not ready to use.** Nothing is published. The public API is there and can be called, but the SDK
sends nothing yet. If your app is written in Flutter or React Native, use
[flutter_adto](https://github.com/ad-to/flutter_adto) or
[react-native-adto](https://github.com/ad-to/react-native-adto).

## What works now

- The public API, `app.adto.Adto`, from Kotlin and from Java: every call can be made from any thread
  and is handled in order. In Java, a call that gives nothing back takes an `AdtoCompletion`, and the
  others take an `AdtoCallback`. `Adto.diagnostics()` says why the SDK did not start. Links, installs and
  events do nothing yet: the calls answer with nothing, or fail with "This version cannot do that
  yet". The choice of `setEnabled` is not saved yet.
- What a request needs, inside the library: signing, one more try when the phone's clock is wrong,
  errors that name no ids, the app's settings and their cache, reading AdTo links, and the files on
  the phone. It is tested against a local server; nothing calls it in an app yet.
- Reading the phone, inside the library: the app's version, install times and certificate, the
  device id and hardware, language, screen and display settings, how the app was opened, the
  connection type, the carrier, the clipboard, Meta's referrer, and the install referrers of Google
  Play, Huawei, Samsung, Xiaomi and vivo. Google Play, Samsung and Xiaomi are tested against fake
  stores. Nothing has been tried on a phone yet.
- The R8 rules that keep the Samsung and Xiaomi referrer libraries working in a release build.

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
