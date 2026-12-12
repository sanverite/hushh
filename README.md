# Neel

**Chat with people around you — no internet needed.**

Neel is a free, open-source chat app for Android and iPhone that works with no internet, SIM, account or phone number. Phones running it connect over Bluetooth and relay each other's messages, so a message can hop from phone to phone across a crowd. It is built first for internet shutdowns, protests and big crowds.

> **Status: pre-alpha.** Every feature below is built: the Bluetooth mesh and its Android and iOS adapters, identity and verification, the sealed store and Panic Wipe, Nearby, Direct Messages and Groups, and every screen. It passes its automated tests on Android and the iOS simulator, but it has had little testing on real phones and none in a real crowd. There is no release yet. Nothing here is ready to rely on for your safety.

## What it does

- **Nearby**: one open room that everyone in range can read and post to. It is public, not private.
- **Direct Messages**: private 1:1 chats, end-to-end encrypted (Noise XX). Phones that relay them can't read them. A message to someone out of range waits on your phone and is sent when they're back.
- **Groups**: private, end-to-end encrypted chats of 3 to 64 people. You join only if you accept the invite. Only the creator adds or removes people; anyone can leave.
- **People and Favourites**: see who is nearby now, and star people to keep them in your list while they're away.
- **No accounts**: your phone creates a random identity on first launch. There is no sign-up and no phone number.
- **Verify in person**: scan a friend's QR code to be sure you're talking to them, not an impostor.
- **Panic Wipe**: hold the logo for 2 seconds to erase everything (messages, identity, favourites and settings).
- **Auto-delete**: stored messages are deleted after 1 hour, 24 hours (default) or 7 days.
- **English and Hindi**: switch the language in Settings.
- **Dark or light**: dark by default; choose light, or follow the phone, in Settings.
- **Relays in the background on Android**: an ongoing notification shows while it relays, with a Stop button; turn it off in Settings. iPhones relay less in the background, as iOS allows.
- **Works with bitchat**: Neel speaks the same Bluetooth protocol as [bitchat](https://github.com/permissionlesstech/bitchat), so the two apps can chat and relay for each other. Neel is an independent project with its own code and is not affiliated with bitchat.

## Screens

| Nearby | Direct Message | People | Panic Wipe |
|---|---|---|---|
| <img src="design/exports/android-native/dark/02b%20Nearby%20%E2%80%94%20active%20feed.png" width="200"> | <img src="design/exports/android-native/dark/04a%20Message%20%E2%80%94%20conversation.png" width="200"> | <img src="design/exports/android-native/dark/03b%20People%20%E2%80%94%20populated.png" width="200"> | <img src="design/exports/android-native/dark/07a%20Panic%20Wipe%20%E2%80%94%20holding%20logo.png" width="200"> |

All screens, in dark and light for both platforms, are in [`design/exports/`](design/exports). The source file is `design/neel.figcraft`.

## How it's built

- One Kotlin Multiplatform codebase with a Compose Multiplatform UI. Only the Bluetooth layer is native per platform.
- The encryption uses libsodium primitives with a Noise_XX_25519_ChaChaPoly_SHA256 handshake.
- Data stored on the phone is kept in a few files, each sealed with XChaCha20-Poly1305 under one key held in the Android Keystore or iOS Keychain. Panic Wipe deletes that key first, so everything becomes unreadable at once.
- The minimum OS versions are Android 8.0 and iOS 16.

The code is written by AI coding agents (Claude Code) and tested by hand on real phones.

## Install on Android

There is no store listing yet. Each release on [GitHub Releases](https://github.com/sanverite/neel/releases) has a signed APK (`neel-<version>.apk`) and its SHA-256 checksum.

1. Download the APK on your phone, open it and allow installs from your browser or file manager when Android asks.
2. To get updates, check the Releases page, or add the repo to [Obtainium](https://github.com/ImranR98/Obtainium) and turn on **Include prereleases** (every release is a pre-release while Neel is pre-alpha).

**Check a copy before installing**, especially one passed to you phone to phone: its signing certificate must be Neel's. On a computer:

```sh
sha256sum -c neel-<version>.apk.sha256       # Linux; on a Mac: shasum -a 256 -c neel-<version>.apk.sha256
apksigner verify --print-certs neel-<version>.apk | grep SHA-256     # apksigner is in the Android SDK build-tools
```

On a phone, without a computer, [AppVerifier](https://github.com/soupslurpr/AppVerifier) shows an installed app's certificate SHA-256 to compare.

Neel's release certificate SHA-256 is:

```
(added when the release key is created, #118; apksigner's format: lowercase hex, no colons)
```

Any APK signed with a different certificate is not Neel: don't install it.

## Build and run

The repo has one shared Kotlin Multiplatform module (`shared/`: core and Compose UI) and two thin app targets (`androidApp/` and `iosApp/`). You need JDK 17 for every build.

### Android (8.0+)

You also need the Android SDK (platform 37). Point `ANDROID_HOME` at it, or put `sdk.dir=...` in `local.properties`.

```sh
./gradlew :androidApp:assembleDebug     # APK in androidApp/build/outputs/apk/debug/
./gradlew :androidApp:installDebug      # install on a connected phone (USB debugging on)
```

Or open the repo root in Android Studio and run `androidApp`.

### iOS (16+)

You also need a Mac with Xcode.

1. Open `iosApp/iosApp.xcodeproj`.
2. Choose your team under **Signing & Capabilities**. If Xcode says the bundle ID is taken, change it to one of your own.
3. Pick your iPhone and press **Run**.

Good to know:

- **A free Apple ID** (a Personal Team) is enough for your own iPhone, but the app stops opening after 7 days until you run it from Xcode again.
- **Sharing builds with others** (TestFlight) needs the paid Apple Developer Program.
- **Java:** Xcode builds the shared Kotlin framework through Gradle, so `java` must be on the `PATH` that Xcode sees (or set `JAVA_HOME`).
- **Project settings:** the Xcode project and `Info.plist` are generated from `iosApp/project.yml`. To change them, edit that file, run `xcodegen` in `iosApp/` (`brew install xcodegen`), and commit the regenerated files.

### Tests

```sh
./gradlew :shared:allTests
```

The shared tests run on the JVM (Android host tests) and on the iOS simulator.

CI (`.github/workflows/ci.yml`) has two jobs:

- **Linux:** runs the tests and builds the Android APK.
- **macOS:** runs the tests on the iOS simulator and builds the iOS app.

It runs on every push to `main` (including PR merges), and on pull requests from `feature/`, `bugfix/`, `hotfix/` and `chore/` branches, when the PR is opened and on each new push to it. PRs from other branches, such as `docs/`, skip CI.

## Project docs

- **Architecture:** [`docs/architecture.md`](docs/architecture.md): requirements, components, data model, failure modes and testing strategy. Its "How to read this" section says where to start.
- **Specs and tickets:** one spec issue per area, [Mesh #32](https://github.com/sanverite/neel/issues/32), [Identity #33](https://github.com/sanverite/neel/issues/33), [Storage #34](https://github.com/sanverite/neel/issues/34), [Messaging #35](https://github.com/sanverite/neel/issues/35) and [App shell #36](https://github.com/sanverite/neel/issues/36), each broken into build tickets as its sub-issues.
- **Vocabulary:** [`GLOSSARY.md`](GLOSSARY.md).
- **Decisions:** [`docs/adr/`](docs/adr) lists the hard-to-reverse decisions, each with a one-line summary; smaller, easy-to-reverse choices are in [`docs/stack.md`](docs/stack.md).
- **Screen design brief:** [`design/BRIEF.md`](design/BRIEF.md).

## Contributing and security

- See [`CONTRIBUTING.md`](CONTRIBUTING.md) to contribute.
- **Found a security problem?** Report it privately as described in [`SECURITY.md`](SECURITY.md). Please don't open a public issue.

## Thanks

Neel stands on the work of these open-source projects. Thank you to everyone who builds them. The app lists them, with their licences, under **Settings → Open-source licences**.

| Project | What Neel uses it for | Licence |
|---|---|---|
| [bitchat](https://github.com/permissionlesstech/bitchat) | The Bluetooth mesh protocol Neel speaks, and iOS code we read and reuse | Unlicense (public domain) |
| [libsodium](https://libsodium.org) | All the cryptography: X25519, ChaCha20-Poly1305, Ed25519, SHA-256 | ISC |
| [Kotlin Multiplatform libsodium bindings](https://github.com/ionspin/kotlin-multiplatform-libsodium) | Calling libsodium from shared Kotlin on Android and iOS | Apache-2.0 |
| [Kotlin](https://kotlinlang.org) | The language and standard library | Apache-2.0 |
| [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines), [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization), [kotlinx-io](https://github.com/Kotlin/kotlinx-io), [kotlinx-datetime](https://github.com/Kotlin/kotlinx-datetime) | The core thread, the sealed files' contents, file access and time | Apache-2.0 |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) and Material 3 | Every screen, on both platforms | Apache-2.0 |
| [AndroidX Activity](https://developer.android.com/jetpack/androidx/releases/activity) and [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) | The Android app shell and the camera for scanning QR codes | Apache-2.0 |
| [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp) | Reading QR codes on Android | Apache-2.0 |
| [qrcode-kotlin](https://github.com/g0dkar/qrcode-kotlin) | Drawing your QR code in Verify | MIT |
| [Checker Framework qualifiers](https://github.com/typetools/checker-framework), [resource-loader](https://github.com/terl/resource-loader) and [SLF4J API](https://github.com/qos-ch/slf4j) | Pulled in by Guava and the libsodium bindings | MIT |
| [libyuv](https://chromium.googlesource.com/libyuv/libyuv) | Camera image conversion inside CameraX | BSD-3-Clause |
| [Gradle](https://gradle.org), the [Android Gradle Plugin](https://developer.android.com/build) and [XcodeGen](https://github.com/yonaskolb/XcodeGen) | Building the apps (not shipped in them) | Apache-2.0, Apache-2.0, MIT |
| [figCraft](https://github.com/storytold/figcraft) | Designing every screen (`design/neel.figcraft`) and exporting them (not shipped in the app) | Apache-2.0 |

## Licence

[Apache-2.0](LICENSE).
