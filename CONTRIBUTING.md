# Contributing

Thank you for helping. This repository is the native Android SDK for AdTo.

- **Bugs and features:** open an issue before a large change.
- **Security issues:** never in public. Write to hello@adto.app with `SECURITY` in the subject.

## Set up

You need JDK 17 or later and the Android SDK with platform 36 (`ANDROID_HOME`, or `sdk.dir` in
`local.properties`). Gradle comes with the repository.

## Checks

CI runs these on every pull request. Run them before you open one.

```bash
./gradlew :adto:check                                 # unit tests, lint, public API, Kotlin level

./gradlew :adto:publishReleasePublicationToBuildFolderRepository
tool/check_package.sh                                 # what an app gets: dependencies, manifest, Java level

./gradlew :r8-check:assembleRelease
tool/check_r8.sh                                      # a release build keeps the store referrer classes

tool/sync_shared.sh --check                           # the shared files are the originals
```

The last one needs a clone of [flutter_adto](https://github.com/ad-to/flutter_adto) next to this
folder, or its path in `FLUTTER_ADTO_REPO`.

## Layout

| Folder | What it is |
|---|---|
| `adto` | The library, `app.adto:adto-android` |
| `adto/src/main/kotlin/app/adto/core` | The device reads every AdTo SDK shares. **Copies: never edit them here** |
| `adto/src/main/kotlin/app/adto/device` | The same reads with types, behind the `Device` interface, so a test can use a fake phone |
| `adto/src/test/resources/fixtures` | Server answers and link cases, the same in every AdTo SDK. Copies too |
| `r8-check` | The smallest app with R8 on, for the check above. Not a sample |

## Rules

- **Shared files.** Change them in flutter_adto first. Then put the new commit in
  `tool/flutter_adto.commit` and run `tool/sync_shared.sh`.
- **Public API.** What is public says so (explicit API mode) and is listed in `adto/api/adto.api`. A
  change to it fails `apiCheck`; run `./gradlew :adto:apiDump` and commit the file with your change.
- **Kotlin level 2.2 and Java 11** are promises to the apps that use the SDK. Raising one is a
  breaking change.
- **Names on the phone.** The state folder and its files keep their names forever. A changed name
  loses the install state of every app already out there.
- **Never break the app.** A read that fails answers with nothing, and nothing blocks the main thread.
- **Versions** are in `gradle/libs.versions.toml`, the SDK's own is in `gradle.properties`. Actions are
  pinned by commit.
- A bug fix starts with a test that fails without it.
- Comments say what and why in words, without ids from an issue tracker or a plan.

Commit messages follow `feat:`, `fix:`, `docs:`, `test:`, `ci:` and `chore:`, with one topic for each
pull request. Your contribution is licensed under the [MIT License](LICENSE).
