<p align="center">
  <a href="https://adto.app"><img src=".github/adto-readme.png" alt="AdTo: Android SDK" width="800"></a>
</p>

# AdTo for Android

The native Android SDK for [AdTo](https://adto.app), written in Kotlin.

**Not published yet.** All parts of the SDK are there and tested, but only on a computer: it was not
tried on a real phone or against the live AdTo server. If your app is written in Flutter or React
Native, use [flutter_adto](https://github.com/ad-to/flutter_adto) or
[react-native-adto](https://github.com/ad-to/react-native-adto).

## What it does

- The public API, `app.adto.Adto`, from Kotlin and from Java: every call can be made from any thread
  and is handled in order. In Java, a call that gives nothing back takes an `AdtoCompletion`, and the
  others take an `AdtoCallback`.
- The links that open the app reach it, in the order they came: through `linkClicks`,
  `addLinkClickListener` and `getInitialLink`, and `handleUrl` for a link inside the app. A link that
  comes before the first listener waits for it for 60 seconds. When the app lets the SDK collect, each link
  is reported to AdTo, later events name it, and `linkResolution` says where it leads. The app waits for
  that for 4 seconds at most. Call `Adto.initialize` in `Application.onCreate`: a later start does not see
  the link that opened the app.
  - An account with its own link domain lists it in `linkDomains`. Otherwise its links can be dropped
    until the SDK knows the account's settings.
  - `getInitialLink` and `handleUrl` answer once the app has shown its first screen. Do not wait for
    them before you show one. At most 50 links wait for that, and then the oldest one is dropped.
- Links that the app makes or reads: `createLink`, `createReferralLink` and `resolveLink`. They work before
  the first screen and without collection. `createLink` needs a key that may create links. A link with all
  its data can have up to 1 MB.
- Customers and events: `identify`, `logout`, `trackEvent`, `trackConversion`, `trackScreenView` and
  `flush`. Events are stored on the phone and sent in batches, with the id of the install once it is
  registered.
- The choice about collection. `setEnabled` saves it, in the same file as the Flutter SDK, and it holds
  at every later launch. `setEnabled(false)` stops what runs, deletes the stored events and
  forgets the customer.
- The install is registered once, at the first screen. It is tried again when that fails, also after a
  restart, and the app gets the answer through `Adto.addInstallListener` and `Adto.currentInstall`.
- The install referrer of the store goes with the registration. One that comes later is sent after it, and
  when it changes the answer, the install listeners get the new one.
- `getAttributionData` gives the server's answer about the install at a later launch too. It asks by the
  device id, or by the install when the app does not let the SDK collect that. With collection off it
  asks nothing. It does not wait for the registration: until then it gives null, or the answer about an
  earlier install on this phone. At the first launch use `Adto.addInstallListener`.
- `Adto.diagnostics()` says what is set up wrongly: a start that failed, a key of the wrong environment,
  a package or link domain that is not as in the dashboard, and a link domain that Android has not
  verified. It sends nothing. It compares with the settings that the SDK last got from the server, and
  says so when there are none.
- An app can have only one AdTo SDK: when another one has left its mark first, this one does not start and
  says so. The published Flutter and React Native SDKs do not leave that mark yet, so do not add this
  SDK to an app that has one of them.
- The app's settings are read from the server at the first screen and kept on the phone. Events that the
  Flutter SDK stored and did not send are sent.
- What a request needs, inside the library: signing, one more try when the phone's clock is wrong, and
  errors that name no ids. It is tested against a local server.
- Reading the phone, inside the library: the app's version, install times and certificate, the
  device id and hardware, language, screen and display settings, how the app was opened, the
  connection type, the carrier, the clipboard, Meta's referrer, and the install referrers of Google
  Play, Huawei, Samsung, Xiaomi and vivo. Google Play, Samsung and Xiaomi are tested against fake
  stores.
- The R8 rules that keep the Samsung and Xiaomi referrer libraries working in a release build.

## What it needs

- Android 7.0 (API 24) or later.
- An app built with Kotlin 2.1 or later, or with Java 11 or later.
- `compileSdk` 30 or later.

It brings Kotlin coroutines and Google's install referrer library, and nothing else. It never asks
for the advertising id permission and does not start by itself.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
