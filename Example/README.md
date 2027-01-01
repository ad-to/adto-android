# AdTo sample for Android

One screen with a button for each call of the SDK, and a list of what came in: the install answer, link
clicks with where they lead, and errors. It talks to the live AdTo server, so use a test environment key.

## Set up

1. In the AdTo dashboard, add an Android app with the package `app.adto.sdktest` and the URL scheme
   `adtosdktest`, or use your own names in step 3.
2. Add the SHA-256 fingerprint of the key that signs the app, so that `https` links open it. For your
   debug key: `keytool -list -v -keystore ~/.android/debug.keystore -storepass android`.
3. Copy `Example/adto.properties.example` to `Example/adto.properties` and fill in the SDK key and the
   host of your links. Git ignores that file. **Never commit a key.** Without one the app starts and says so.

`Create link` needs a key that may create links.

## Run

From the root of the repository, with a phone connected:

```bash
./gradlew :example:installDebug      # debug
./gradlew :example:installRelease    # with R8, as an app in a store
```

Both have the same package and signature, so one replaces the other. In Android Studio, open the root of
the repository and run `example`.

### With the advertising ID

`adId=true` in `Example/adto.properties`, or `-PadId=true` on the command line, adds `adto-android-adid`. The first line
on the screen then says `Started, with the advertising ID`:

```bash
./gradlew -PadId=true :example:installDebug
```

It goes only with the registration of a new install, so uninstall the app before.

## Try

- **A link that opens the app:** `Create link`, `Copy`, paste it in a chat and tap it there. `Open` does the
  same from inside the app.
- **An install from a link:** create a link, send it to yourself, uninstall the app, tap the link, install the
  app again and open it. The install answer says which link it was. Without the Play Store the server
  can only compare the phone with the tap (`fingerprint`).
- **A referral:** `Referral link` makes the link of the customer in the field above. Another phone that
  installs from it and identifies another customer is the referral. A phone that had the app before is not.
- **No collection:** switch it off. Nothing is sent then, except what you ask for: a new link or `Resolve`.

Every line is in the log too (the log cuts very long ones): `adb logcat -s AdtoSample AdTo`.
