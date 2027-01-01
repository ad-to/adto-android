<p align="center">
  <a href="https://adto.app/?utm_source=adto-android&amp;utm_medium=readme"><img src=".github/adto-readme.png" alt="AdTo: Android SDK" width="800"></a>
</p>

# AdTo for Android

With [AdTo](https://adto.app/?utm_source=adto-android&utm_medium=readme) you make links to your app. This SDK opens them on the right screen, also when
the user has to install the app first. It tells you which link brought each install, and it reports sign-ups,
purchases and other events.

> [!IMPORTANT]
> **This is a beta.** The SDK was tried against the live AdTo server on an Android emulator and on a real phone with
> Android 13, but not yet with an install from a store. The API can still change. For Flutter and React Native apps use
> [flutter_adto](https://github.com/ad-to/flutter_adto) and
> [react-native-adto](https://github.com/ad-to/react-native-adto).

[Install](#install) • [Setup](#setup) • [Open links](#open-links) • [Install attribution](#install-attribution) • [Events](#customers-and-events) • [Consent](#consent) • [Create links](#create-links) • [Testing](#test-your-setup) • [Common problems](#common-problems)

## Requirements

- Android 7.0 (API 24) or later, and `compileSdk` 30 or later.
- An app in Kotlin 2.1 or later, or in Java 11 or later.
- One AdTo SDK per app. Do not add this one to an app that has `flutter_adto` or `react-native-adto`.

The SDK brings Kotlin coroutines and Google's install referrer library. Its manifest adds three permissions to your app:
`INTERNET`, `ACCESS_NETWORK_STATE` and Huawei's `GET_COMMON_DATA`. Google's library adds one of its own. You need no R8
or ProGuard rules. The SDK runs only in the app's main process.

An app that moves from our Flutter SDK to this one keeps its install.

## Install

Add our Maven repository to your app, in `settings.gradle.kts`. Only the SDK comes from there. What it needs comes
from Google and Maven Central:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.adto.app")
            content { includeGroup("app.adto") }
        }
    }
}
```

Then add the SDK in the app's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("app.adto:adto-android:1.0.0-beta.2")
}
```

## Setup

### 1. Get your SDK key

Sign up at [dashboard.adto.app](https://dashboard.adto.app/login?tab=signup&utm_source=adto-android&utm_medium=readme) and pick a username. Your links will be on
`YOUR_USERNAME.adto.app`. Your **SDK key** (`adto_pub_…`) is in **Dashboard → Settings → Developers → SDK keys**.

Only the SDK key goes in the app. The account key (`adto_…`) is for servers and must stay secret. For debug
builds, use a [test key](#use-a-test-key).

### 2. Add your app to the dashboard

In [Dashboard → Apps](https://dashboard.adto.app/dashboard/apps), add your app and save these fields:

| Field | What to enter |
|---|---|
| **Android package** | The `applicationId` of your app, such as `com.example.myapp` |
| **Play Store URL** | Where people without the app go |
| **Android app scheme** | Your URL scheme without `://`, such as `myapp`. Leave it empty if you have none. |
| **SHA-256 fingerprints** | The fingerprint of each certificate that signs your app |

Android opens your links in the app only when the fingerprint is right. Add one for each kind of build:

- **From Google Play:** in Play Console, under **Setup → App signing**, the app signing key certificate.
- **Debug builds:** run this and copy the line `SHA256`.

```bash
keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android
```

Then select **Verify** next to **App Links file**. Android reads this file to learn which app may open your links.

### 3. Let your app open your links

In `AndroidManifest.xml`, name your `Application` class and add the two link filters to the activity that starts your app:

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application
        android:name=".ExampleApp"
        android:label="My app">
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:launchMode="singleTask">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>

            <!-- Your links. -->
            <intent-filter android:autoVerify="true">
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="https" android:host="YOUR_USERNAME.adto.app" />
            </intent-filter>

            <!-- Your URL scheme, if you have one. -->
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="myapp" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

- Write the whole host: `*.adto.app` does not work.
- Keep the two link filters apart. Only the first one has `autoVerify`.
- With `singleTask` or `singleTop` a link goes to the open activity. Without it, Android opens a second one.
- If a splash activity takes the link and passes the intent on, that is fine. The SDK counts the link once.

### 4. Start the SDK

Start it in `Application.onCreate`. A later start does not see the link that opened the app. `initialize` returns at once
and never throws. In Kotlin:

```kotlin
import android.app.Application
import app.adto.Adto
import app.adto.AdtoConfig

class ExampleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Adto.initialize(this, AdtoConfig.Builder("adto_pub_your_sdk_key").build())
    }
}
```

<details>
<summary>Java</summary>

```java
import android.app.Application;
import app.adto.Adto;
import app.adto.AdtoConfig;

public class ExampleApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Adto.initialize(this, new AdtoConfig.Builder("adto_pub_your_sdk_key").build());
    }
}
```

</details>

### 5. Make a link to test with

In **Dashboard → Links**, make a link. Under **Advanced options**, set its
**Android deep link path** to a place in your app, such as `products/42`.
Your app gets it as `linkResolution.deepLinkPath`. Below, `YOUR_SLUG` is this link.

## Open links

The SDK sees the link that starts your app by itself. A link that comes while the app is open needs one call, in
`onNewIntent`. Both come to your app through `linkClicks`. In Kotlin:

```kotlin
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.adto.Adto
import app.adto.AdtoLinkClick
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Show your first screen here.
        lifecycleScope.launch {
            Adto.linkClicks.collect { click ->
                // Links from handleUrl go to its caller, so they are left out here.
                if (!click.inApp) open(click)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Adto.onNewIntent(intent)
    }

    private fun open(click: AdtoLinkClick) {
        // The route in the tapped address, or else the one saved with the link.
        val route = click.clickParams?.deepLink ?: click.linkResolution?.deepLinkPath
        if (route != null) showScreen(route) // Your own code, such as "products/42".
    }
}
```

<details>
<summary>Java</summary>

```java
import android.content.Intent;
import android.os.Bundle;
import androidx.activity.ComponentActivity;
import app.adto.Adto;
import app.adto.AdtoCancellable;
import app.adto.AdtoLinkClick;

public class MainActivity extends ComponentActivity {
    private AdtoCancellable links;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Show your first screen here.
        links = Adto.addLinkClickListener(click -> {
            if (!click.getInApp()) open(click);
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Adto.onNewIntent(intent);
    }

    @Override
    protected void onDestroy() {
        links.cancel();
        super.onDestroy();
    }

    private void open(AdtoLinkClick click) {
        String route = null;
        if (click.getClickParams() != null) route = click.getClickParams().getDeepLink();
        if (route == null && click.getLinkResolution() != null) route = click.getLinkResolution().getDeepLinkPath();
        if (route != null) showScreen(route); // Your own code, such as "products/42".
    }
}
```

</details>

- A link comes to `linkClicks` after your app's first screen, so show that screen at once and open the route when it
  comes.
- `linkResolution` is what is saved with the link: `deepLinkPath`, `metadata` and more. The app waits for it for up
  to 4 seconds, and at the very first launch for up to 2.5 seconds more. It is `null` when no answer came, and when
  [collection is off](#consent).
- `clickParams` is what the tapped address carries: `deepLink` (from `adto_deeplink`), `campaign`, `query` and more.
- A link that comes before the first listener waits for it for up to 60 seconds. Only the newest one waits.
- The same address again within 10 seconds counts as one tap.
- AdTo's pages can also open the app with your URL scheme. Such a link looks like
  `myapp://products/42?adto_l=YOUR_USERNAME/YOUR_SLUG`, and comes in `linkClicks` too. It needs the `adto_l`.
- The SDK leaves other addresses alone, such as the return from a sign-in. Handle them as before.

The samples below are in Kotlin, and suspend functions need a coroutine. In Java the same calls take a callback, which
answers on the main thread. Calls that give nothing back (`setEnabled`, `logout`, `flush`) take an `AdtoCompletion` in
place of the callback.

<details>
<summary>Java</summary>

```java
Adto.getAttributionData(new AdtoCallback<AdtoInstall>() {
    @Override
    public void onSuccess(AdtoInstall install) {
        Log.d("MyApp", install != null && install.getMatched() ? "From a link" : "From no link");
    }

    @Override
    public void onError(AdtoError error) {
        Log.d("MyApp", "No answer", error);
    }
});
```

</details>

### Your own link domain

If your links are on a domain such as `links.example.com`, add a line for it next to the first host in the manifest,
`<data android:scheme="https" android:host="links.example.com" />`, and list the domain when you start the SDK:

```kotlin
val config = AdtoConfig.Builder("adto_pub_your_sdk_key")
    .linkDomains(listOf("links.example.com"))
    .build()
Adto.initialize(this, config)
```

Without the list, a link on this domain can be lost at the first launch. To connect a domain, see [Custom domains](https://docs.adto.app/links/custom-domains/).

### Links inside your app

When the user taps a link inside your app, for example in a chat, ask the SDK first:

```kotlin
suspend fun openInApp(url: String) {
    val click = Adto.handleUrl(url)
    if (click != null) {
        open(click)
    } else {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) // Not an AdTo link.
    }
}
```

<details>
<summary>Ask once for the link that started the app</summary>

```kotlin
val click = Adto.getInitialLink()
if (click != null) open(click)
```

Open the first link from here or from `linkClicks`, not from both. When a link started the app, the answer comes only
after the first screen, so do not wait for it before you show one. When the app was started without a link, `null` comes
at once.

`handleUrl` waits for the first screen too. At most 50 links wait there, and then the oldest one is dropped.

</details>

## Install attribution

A new user taps your link, installs the app and opens it. The SDK registers the install at the first screen, and
`installs` gives the answer:

```kotlin
import app.adto.Adto

// A new listener first gets the current answer again, so remember that the link was opened.
// Save this (SharedPreferences) if it must hold after a restart too.
private var hasOpenedInstallLink = false

suspend fun followInstall(showScreen: (String) -> Unit) {
    Adto.installs.collect { install ->
        if (install.matched) println("This install came from ${install.slug ?: "a link"}")
        val route = install.routing?.deepLink ?: install.deepLink
        if (route != null && !hasOpenedInstallLink) {
            hasOpenedInstallLink = true
            showScreen(route)
        }
    }
}
```

Start it in `onCreate`, in its own `lifecycleScope.launch`. In Java use `Adto.addInstallListener`.

- **`matched`** says that the install counts for the link. `matchConfidence` is then `guaranteed` or `high`.
- **The route can be there without `matched`**, when the match is good enough to open a screen but not to count.
- A better answer can come later, for example when the store answers late.
- Without a connection the SDK tries again, also at later launches, for up to 14 days.
- `currentInstall` is the last answer of this launch.

`installs` usually answers only at the first launch. Later, ask with `getAttributionData()`:

```kotlin
try {
    val install = Adto.getAttributionData()
    println(if (install?.matched == true) "From ${install.slug ?: "a link"}" else "From no link")
} catch (e: AdtoError) {
    println("No answer: ${e.message}")
}
```

It is `null` when the server knows no install, or when collection is off. At the first launch use `installs`: until the
install is registered, this call gives `null` or the answer about an earlier install on this phone.

### Stores

The store can tell the app which link was tapped. The SDK asks it at the first launch, and waits up to 5 seconds.

| Store | What you add |
|---|---|
| Google Play | Nothing |
| Huawei AppGallery, vivo | Nothing |
| Samsung Galaxy Store | `implementation("store.galaxy.samsung.installreferrer:samsung_galaxystore_install_referrer:4.0.0")` |
| Xiaomi GetApps | `implementation("com.miui.referrer:homereferrer:1.0.0.7")` |

Only Google Play is known to pass the link on. For the other stores, test with a real install first.

## Customers and events

Call `identify` after a sign-up or sign-in, and at launch when the user is still signed in. Call `logout` when they
sign out.

```kotlin
Adto.identify(
    AdtoUser.Builder(user.id)
        .name(user.name)
        .email(user.email)
        .signInMethod(AdtoSignInMethod.GOOGLE)
        .build(),
)

Adto.logout()
```

Leave out what you do not know. Pass `signInMethod` only right after a sign-up or sign-in.

```kotlin
Adto.trackEvent("level_up", mapOf("level" to 3, "character" to "wizard"))
Adto.trackScreenView("product", mapOf("id" to 42))
```

Report each purchase with `trackConversion`:

```kotlin
Adto.trackConversion(
    AdtoConversion.Builder(9.99)
        .currency("EUR")
        .productId("pro_yearly")
        .transactionId(purchase.orderId) // The same purchase again counts once.
        .originalTransactionId(purchase.purchaseToken)
        .store(AdtoStore.PLAY)
        .purchaseType(AdtoPurchaseType.SUBSCRIPTION)
        .build(),
)
```

For a refund, add `.transactionType(AdtoTransactionType.REFUND)` and pass the amount that was given back.

- Events are sent every 30 seconds, or as soon as 20 wait. After a failed send they wait for the next regular one.
  `Adto.flush()` sends them now.
- Without a connection they wait on the phone for up to 7 days, at most 1,000 of them.
- An event over 32 KB is dropped.

More: [Events](https://docs.adto.app/sdk/events/) and [Revenue](https://docs.adto.app/sdk/revenue/).

## Consent

If you must ask the user first, start with collection off, and pass on every answer:

```kotlin
Adto.initialize(this, AdtoConfig.Builder("adto_pub_your_sdk_key").enabled(false).build())
```

```kotlin
suspend fun userAnswered(isAllowed: Boolean) {
    try {
        Adto.setEnabled(isAllowed)
    } catch (e: AdtoError) {
        println("The answer could not be saved: ${e.message}") // Try again later.
    }
}
```

- **Before the answer** nothing is reported. Events wait on the phone. The last 10 opened links wait too, but only
  until the app is closed.
- **After a yes** the SDK registers the install and sends what waited.
- **After a no** waiting events are deleted and the customer is forgotten. After a new yes, call `identify` again.
- The answer is saved, and wins over `enabled` at every later launch.
- Links still open while collection is off, but without `linkResolution`. `createLink`, `createReferralLink` and
  `resolveLink` still go to the server when you call them.

## Create links

Each customer has one referral link. The first call makes it, and later calls give the same one. `campaign` counts only
at that first call; without it the campaign is `referral`:

```kotlin
val link = Adto.createReferralLink(user.id)
share(link.url)
```

In the app of the invited user, `install.link?.referrerCustomerId` says who invited them. See
[Referral programs](https://docs.adto.app/guides/referral-programs/).

<details>
<summary>Make other links, and read a link</summary>

Other links need an SDK key with **Allow creating and changing links (links:write)**, from **Settings → Developers →
SDK keys**. Anyone can read a key out of an app, so use this only if you need it.

```kotlin
val request = AdtoLinkRequest.Builder("spring-sale")
    .target("https://example.com/spring")
    .iosDeepLinkPath("products/42")
    .androidDeepLinkPath("products/42")
    .metadata(mapOf("promo" to "spring"))
    .build()

try {
    share(Adto.createLink(request).url)
} catch (e: AdtoError) {
    if (e.statusCode == 409) println("This slug is taken") else throw e
}
```

The link belongs to this app, unless you set `appId`. With all its data it can have up to 1 MB. To read a link without
counting a click:

```kotlin
val link = Adto.resolveLink("YOUR_USERNAME", "spring-sale")
println(link.deepLinkPath ?: "No route")
```

</details>

## Privacy

Your app can choose:

- **if** the SDK collects, with `enabled` and `setEnabled` (see [Consent](#consent)).
- **what** it collects, with `collect`: a set of `AdtoCollection.DEVICE_TIER`, `AdtoCollection.OEM_REFERRERS` and
  `AdtoCollection.AD_ID`. The last one needs the [library for the advertising ID](#advertising-id).

Read [Device data and privacy](https://docs.adto.app/sdk/device-data-and-privacy/) and
[Privacy and data](https://docs.adto.app/guides/privacy-and-data/) before you fill in the Data safety form in Play Console.

### Advertising ID

The SDK does not read Google's advertising ID, and asks for no permission for it. If you want it, add a second library
from the same repository, with the version of the SDK in the place of `VERSION`. It is there from the next version on:
`1.0.0-beta.2` does not have it.

```kotlin
implementation("app.adto:adto-android-adid:VERSION")
```

It adds the permission `com.google.android.gms.permission.AD_ID` and a part of Google Play services to your app. Then
give its provider to the SDK:

```kotlin
import app.adto.Adto
import app.adto.AdtoCollection
import app.adto.AdtoConfig
import app.adto.adid.AdtoAdId

val config = AdtoConfig.Builder("adto_pub_your_sdk_key")
    .advertisingIdProvider(AdtoAdId.provider(this))
    .collect(setOf(AdtoCollection.OEM_REFERRERS, AdtoCollection.AD_ID)) // No DEVICE_TIER, see below.
    .build()
Adto.initialize(this, config)
```

<details>
<summary>Java</summary>

```java
AdtoConfig config = new AdtoConfig.Builder("adto_pub_your_sdk_key")
        .advertisingIdProvider(AdtoAdId.provider(this))
        .collect(EnumSet.of(AdtoCollection.OEM_REFERRERS, AdtoCollection.AD_ID)) // No DEVICE_TIER, see below.
        .build();
Adto.initialize(this, config);
```

</details>

- **In Play Console**, declare that your app uses an advertising ID under **App content → Advertising ID**, and name it
  in the Data safety form. An app for children must not add this library:
  [Google does not allow it](https://support.google.com/googleplay/android-developer/answer/9893335). If your app is for
  children and adults, give a provider that returns null for a child or a user whose age you do not know. Ask
  the age before you turn the SDK on (`enabled(false)`, then `setEnabled(true)`): an install that is registered
  without the ID does not get it later.
- **Leave out `DEVICE_TIER`.** Google does not allow
  [connecting the advertising ID to a persistent device ID](https://support.google.com/googleplay/android-developer/answer/9857753)
  such as `ANDROID_ID`, for advertising or for analytics, and the device tier sends `ANDROID_ID` with the same
  registration. Without `collect` both are sent.
- **What you lose without `DEVICE_TIER`:** not only `ANDROID_ID`, but also the model and the screen, so AdTo matches
  fewer installs that have no store referrer. It also cannot count active devices, recognise a reinstall, flag an
  emulator or know your [test devices](https://docs.adto.app/start/fraud-rules/#test-devices).
- **The ID goes only with the registration of the install.** Events do not carry it, and an install that is registered
  already does not get it later, also not when you add the library in an update.
- When the user deleted the ID or limited ad tracking, AdTo gets only that, and no ID. On a phone without Google Play
  services nothing is read. The registration waits at most 1.5 seconds for the ID.
- [Consent](#consent) counts here too: nothing is read before a yes or after a no.

## Test your setup

### Use a test key

A test environment keeps your tests out of your real numbers. Create it in **Dashboard → Settings → Test
environment**, and use its key in debug builds. `BuildConfig` needs `buildFeatures { buildConfig = true }`:

```kotlin
val config = if (BuildConfig.DEBUG) {
    AdtoConfig.Builder("adto_pub_your_test_key")
        .environment(AdtoEnvironment.TEST) // diagnostics() warns when the key is not a test key.
        .debugLogging(true)
        .build()
} else {
    AdtoConfig.Builder("adto_pub_your_sdk_key").build()
}
Adto.initialize(this, config)
```

The test environment is a separate account. Its links are on `t-YOUR_USERNAME.adto.app`, so add that host to the
manifest of the debug build, for example in `src/debug/AndroidManifest.xml`. Switch to **Test** at the top of the
dashboard's sidebar and make a link there: an install with the test key never matches a link of your live account. Your
apps are copied when you create the environment, so make later changes in both.

### Check the setup

`diagnostics()` compares your app with the dashboard. Call it from a debug button, after the first screen:

```kotlin
suspend fun checkAdto() {
    val report = Adto.diagnostics()
    for (problem in report.startErrors + report.warnings) println("AdTo: $problem")
    if (report.isOk) println("AdTo: no problem found")
}
```

| It says | What to do |
|---|---|
| `The dashboard has package …, this build is …` | Correct the package in the dashboard |
| `… is not declared in the manifest intent filter.` | [Add the host](#3-let-your-app-open-your-links) to the manifest |
| `… is not verified, so its links open the browser …` | Check the fingerprint and `autoVerify`, then install the app again |
| `The link domain … is not in AdtoConfig.linkDomains …` | [List the domain](#your-own-link-domain) |
| `This build expects a test key, but …` | Use the key of the other environment |
| `The app could not be compared with the dashboard …` | Check the key and the connection, turn collection on, and try again |

The two App Links lines come only on Android 12 or later.

With `debugLogging` the SDK also writes what it does to the log:

```bash
adb logcat -s AdTo
```

After `diagnostics()`, a line that starts with `Diagnostics:` says whether the install is registered.

### Test a link

These work on an emulator and on a phone. The first asks Android whether it checked your domain. The host must say
`verified`. It needs Android 12 or later.

```bash
adb shell pm get-app-links com.example.myapp
adb shell am start -W -a android.intent.action.VIEW -d "https://YOUR_USERNAME.adto.app/YOUR_SLUG" com.example.myapp
```

The second names your app, so it does not show whether the domain is verified. For that, tap the link in another app.
Test with the app closed and with the app open.

The screen that opens is the path saved with `YOUR_SLUG`. To test without a saved path, add `?adto_deeplink=products/42`
to the link.

### Test an install

This needs a phone, and your app in Google Play.

1. Save the **Play Store URL** in the dashboard.
2. Uninstall the app: `adb uninstall com.example.myapp`
3. Tap your link. Google Play opens.
4. Install the app there and open it.

`installs` then gives `matched` `true` and `referrerSource` `google_play`. To test again, start at step 2 with a new tap:
one tap counts for one install. Clearing the app's data is not enough, because Google Play then still names the old tap.
`isReinstall` can be `true`, and that is fine.

## Go live

- [ ] **Verify** in the dashboard finds your app, with the fingerprint from Play Console.
- [ ] The release build has the host in the manifest, the live SDK key and no `debugLogging`.
- [ ] `diagnostics()` finds no problem.
- [ ] A link opens the right screen on a phone, with the app closed and open.
- [ ] A test install came back with `matched` `true`.
- [ ] `identify` and `trackConversion` are called, and your consent question calls `setEnabled`.
- [ ] Your privacy policy and the Data safety form are up to date.

## Common problems

| What you see | Why | What to do |
|---|---|---|
| A tap opens the browser, not the app | Android has not verified the domain | Compare the fingerprint of this build with the dashboard, then install the app again. Use our [file checker](https://adto.app/tools/assetlinks-validator?utm_source=adto-android&utm_medium=readme). |
| It works in debug, not from Google Play | Google Play signs the app with another key | Add the fingerprint from Play Console |
| A link opens nothing while the app is open | The SDK did not get the new intent | Call `Adto.onNewIntent(intent)` in `onNewIntent` |
| The link that starts the app is lost | The SDK started too late, or does not know the domain | Start it in `Application.onCreate`, and list [your own domain](#your-own-link-domain) |
| `linkResolution` is `null` | Collection is off, or no answer came in time | Use `clickParams?.deepLink`, or call `resolveLink` |
| A screen opens twice | Two listeners run, or `getInitialLink` opens the link too | Open links from one place, and cancel listeners in `onDestroy` |
| `getInitialLink` or `handleUrl` does not return | They wait for the first screen | Show a screen first |
| `installs` gives nothing | The install was registered at an earlier launch, or collection is off | Call `getAttributionData()`. If collection is off, call `setEnabled(true)` first. |
| `matched` is `false` after a tap | The app did not come from the store page of the tap, or it was only updated | Look at `installState` and `fraudFlags`, then [test again](#test-an-install) |
| With `debugLogging`, the log says `API 401` | The server does not accept the key | Copy the SDK key again |
| `Adto was called before Adto.initialize …` | A call came before the start, and did nothing | Check `android:name` in the manifest |
| `createLink` fails with status 403 | The key may not create links | Use a key with [links:write](#create-links) |

More: [Troubleshooting](https://docs.adto.app/guides/troubleshooting/).

## More

- [Documentation](https://docs.adto.app/), with samples for Flutter and React Native. The dashboard is the same.
- [How attribution works](https://docs.adto.app/start/how-attribution-works/)
- [Changelog](CHANGELOG.md) and [Contributing](CONTRIBUTING.md)
- [MIT License](LICENSE)
