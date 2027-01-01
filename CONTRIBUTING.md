# Contributing

Thank you for helping. This repository is the native Android SDK for AdTo.

- **Bugs and features:** open an issue before a large change.
- **Security issues:** never in public. Write to hello@adto.app with `SECURITY` in the subject.

## Set up

You need JDK 17 or later and the Android SDK with platform 36 (`ANDROID_HOME`, or `sdk.dir` in
`local.properties`). Gradle comes with the repository.

## Checks

CI runs these on every pull request. The two for a release run only when a file of the release changes. Run
them before you open one.

```bash
./gradlew :adto:check :adto-adid:check                # unit tests, lint, public API, Kotlin level

./gradlew publishReleasePublicationToBuildFolderRepository
tool/check_package.sh                                 # what an app gets: dependencies, manifest, Java level

./gradlew :r8-check:assembleRelease
tool/check_r8.sh                                      # a release build keeps the store referrer classes, and has the
                                                      # advertising id only when the app added it

./gradlew :example:testDebugUnitTest :example:assembleRelease    # the sample app: its test, and it builds
./gradlew -PadId=true :example:testDebugUnitTest :example:assembleRelease    # and with the advertising id

tool/release_test.py                                  # the release script
tool/check_install.sh build/repo                      # a new app gets the libraries from a Maven repository, and builds

tool/sync_shared.sh --check                           # the shared files are the originals
```

The last one needs a clone of [flutter_adto](https://github.com/ad-to/flutter_adto) next to this
folder, or its path in `FLUTTER_ADTO_REPO`.

## Layout

| Folder | What it is |
|---|---|
| `adto` | The library, `app.adto:adto-android` |
| `adto-adid` | The advertising id, `app.adto:adto-android-adid`. Only this one has the permission for it and Google's code that reads it |
| `adto/src/main/kotlin/app/adto/core` | The device reads every AdTo SDK shares. **Copies: never edit them here** |
| `adto/src/main/kotlin/app/adto/device` | The same reads with types, behind the `Device` interface, so a test can use a fake phone |
| `adto/src/main/kotlin/app/adto` | The public API. `Adto` only passes calls on |
| `adto/src/main/kotlin/app/adto/internal` | The SDK itself |
| `adto/src/test/kotlin/app/adto/testing` | `Harness`: the whole SDK on fakes, and on time that only the test moves |
| `adto/src/test/resources/fixtures` | Server answers and link cases, the same in every AdTo SDK. Copies too |
| `adto/src/test/resources/fixtures/behaviour` | What every AdTo SDK must do, as cases. A copy; its README says of what. `BehaviourCasesTest` runs every case for Android |
| `adto/src/test/resources/fixtures/flutter-state` | State folders written by the Flutter SDK's own code, which this SDK has to read. Its README says how they were made |
| `Example` | The sample app, to try the SDK on a phone against the live server. [Its README](Example/README.md) says how |
| `r8-check` | The smallest app with R8 on, for the check above. Not a sample |

## How the SDK works inside

- **One line.** All state is in `Core`, and all work on it runs as commands on one thread, in the
  order of the calls (`Line`). So there are no locks. A command never waits: it is no `suspend`
  function.
- **Jobs beside the line** do what waits: requests, reads of the phone, timers. They hold no state
  and come back with `line.run { core -> … }`.
- **The saved choice** (`SdkStateStore`) is read when `Core` is made, before any call. A file that
  cannot be read is not "nothing saved": collection is off, and the file is left alone. It is read again
  when the app comes to the screen. An opt-out that could not finish is done again then too.
- **The app's screens** (`AppStarts`). A process can run without a screen, for a push message or a job.
  Then nobody opened the app, and only the stored events of a registered install are sent. What Android
  says about activities from before the start is read from its source and not tried on a phone.
- **When the work runs.** `Core.enabled` is the choice. `Core.collecting` is later: the first screen was
  shown and the settings were waited for. A slot sends from `collectionOn` on. What comes earlier waits
  in the slot. All of it starts in one place, `Core.collectWithSettings`.
- **Opt-out** (`Consent`). Every request of the SDK's own needs a `SendPermit`, taken in the same step
  that builds the request. `setEnabled(false)` revokes them all, so nothing is sent after it has
  returned. It never cancels a job: put a sleep or a read of the phone into `core.untilOptOut`, which
  answers null when an opt-out ended it, and save how the job ended with `core.save`.
- **The event queue** (`EventQueue`) keeps each event as one line of text and changes no line it did not
  write. `EventSender` sends a batch. A file that cannot be read is left alone, and read again when the app
  comes to the screen.
- **The registration of the install** (`InstallRegistrar`). One try runs at a time. It reads the phone, sends
  the registration, at most twice, and saves how it ended in the install's own file (`InstallStateStore`).
  All tries of an install carry the same `install_attempt_id`, so the server counts one, also when an
  answer got lost. Never make a new one for a retry. The next try comes after a pause, when a connection
  is back, or at the next start, and tries stop after two weeks.
- **The install referrer** (`LateClaims`). The registration waits for the stores, but always leaves at its
  limit: a store can be stuck for good, and events wait for the registration. `pickReferrer` says which
  store's answer the server gets. What comes later is claimed once, and while the answer is not final the
  next five starts ask again. Such a start is counted before it asks. An answer that is not from AdTo, or
  that names no install, settles nothing. When the server repeats its answer to an earlier try, it did not
  look at the referrer of this one: a final one is claimed at once, and stays open until the server has
  answered that.
- **Links.** `LinkEntry` reads the intents, on the main thread and in place, and posts what it found.
  `LinkPipeline` numbers each link as it arrives, before anything waits, and gives the links to the
  listeners in that order. At most 50 links wait for the first screen or the settings: then the oldest
  one is dropped, and `handleUrl` answers null for it although it is an AdTo link. What it sends goes
  through `LinkReports`. No report can keep a link from the app: they are not waited for, and the
  look at what a link is ends after 4 seconds. Links are reported in the order they came: one whose
  account has to be looked up holds the later reports back, for 1.5 seconds at most. A link counts as
  read by `getInitialLink` unless its caller turns out to be cancelled (`lost` in `Reply`).
- **Reports of links** (`ServerLinkReports`). A link that opened the app is a click and an open, one that was
  tapped inside the app only an open. The open is saved before it is sent, so an event right after the link
  names it. When the server says that the link is not live (404 or 410), events name the newest open before
  it that was not refused. An answer without `x-request-id` is not from AdTo and says nothing about a link
  or a batch of events.
- **No report names the install of another phone.** A backup brings the SDK's files along. So
  `InstallSlot.installId` is null until the file of the install was compared with this phone, also after a try
  when the phone did not say when it got the app. A late claim and the open of a link name only that id.
  `Core.installId` is what events name. It can also be one that nobody could compare, or one that
  `getAttributionData` learned: that is kept only when nobody will register this install any more (`isSettled`).
- **The app's calls about links** (`LinkApi`) are not reports: they need no screen and no consent, and a no
  does not stop them. The data of a link is never cut. `createLink` fails when the request is over 1 MB, when more
  than 32 maps and lists are inside each other, when one of them throws while it is read, or when they have far
  more values than fit, sent or not. A copy counts each value while it reads it, so data without an end cannot
  hold the app (`EventMetadata.kt`, for events too). Only a value that
  JSON does not have, and one whose key is not text, a number or a boolean, is left out. A new link names
  this app (`package_name` and `platform`), because an account can have several.
- **Customers and events** (`Telemetry`). An event is complete when it is stored, with the customer, the
  last link and the session of that moment. `identify` saves the customer, then its event, then the values
  that a repeat is compared with. So a process that ends in between names nobody wrongly, and sends the
  event twice and not never. A logout forgets the customer before it sends.
- **What the app asks about** (`Reports`). `AttributionRead` asks the server about the install, and
  `Diagnostics` compares the app with the settings from the server. `diagnostics()` sends nothing. Its
  answer goes to the app alone, so it can name a package and a link domain; the log cannot.
- **One AdTo SDK in an app** (`SdkMark.kt`). The first one leaves its name in the system property
  `app.adto.sdk`, and any other finds it there and does not start. An SDK on top of this one starts it with
  its own name (`Sdk.initialize`), and leaves no other.
- **Slots** (`Slots.kt`) are the parts that `Core` calls without knowing their code. `Wiring` says
  which code fills each one.
- **Seams** (`Seams.kt` and `Device`) are the way to the network, the clock, the disk and the phone. No
  test uses the real ones, except the tests of those.
- **Tests** run the whole SDK through `Harness`. `WorkingSlots` stands in for an install and links
  that a test is not about. `installHarness()` and `linkHarness()` have the real parts, and a server that takes
  every install or knows every link.

## Rules

- **Shared files.** Change them in flutter_adto first. Then put the new commit in
  `tool/flutter_adto.commit` and run `tool/sync_shared.sh`.
- **Public API.** What is public says so (explicit API mode) and is listed in `adto/api/adto.api`. A
  change to it fails `apiCheck`; run `./gradlew :adto:apiDump` and commit the file with your change.
  `adto-adid` has the same in `adto-adid/api/adto-adid.api`.
- **No advertising id in `adto`.** Neither the permission `AD_ID` nor Google Play services may come with it, also
  not from a dependency: an app for children may not have them. `NoAdvertisingIdTest`, `check_package.sh` and
  `check_r8.sh` look. No log and no text of the SDK names the id.
- **Kotlin level 2.2 and Java 11** are promises to the apps that use the SDK. Raising one is a
  breaking change.
- **Names on the phone.** The state folder and its files keep their names forever. A changed name
  loses the install state of every app already out there. The property `app.adto.sdk` stays too: by it one
  SDK finds another.
- **Never break the app.** A read that fails answers with nothing, and nothing blocks the main thread.
  Java can give null where the type says it cannot, and nothing checks it (`-Xno-param-assertions`): a
  public function that needs the value asks `orNull` first, and `JavaNullTest` calls it with null. A call
  with a callback is answered once, on the main thread, whatever happens: `JavaAnswersTest`.
- **Versions** are in `gradle/libs.versions.toml`, the SDK's own is in `gradle.properties` and
  `Version.kt`. Actions are pinned by commit. [RELEASING.md](RELEASING.md) says how a version is published.
- A bug fix starts with a test that fails without it.
- Comments say what and why in words, without ids from an issue tracker or a plan.

Commit messages follow `feat:`, `fix:`, `docs:`, `test:`, `ci:` and `chore:`, with one topic for each
pull request. Your contribution is licensed under the [MIT License](LICENSE).
