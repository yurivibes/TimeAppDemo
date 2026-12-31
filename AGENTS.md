# TimeAppDemo — Agent Guide

## Purpose
A small Kotlin Multiplatform / Compose Multiplatform app (Android + iOS) with two screens: a landing
button and a time screen that, while open, subscribes over MQTT to `mt/system/time` on the broker at
`www.monkeytester.pro:1883` and shows the published time text plus today's date. It is a demo and also a
MonkeyTester visual-test fixture: the cases in `mt-tests/` have the test server publish a time, tap through
the app and compare screenshots. Nothing calls the app except a human or MonkeyTester (through the device
UI); the app calls only the broker (it never publishes).
See README.md (build/run, MonkeyTester build scripts) and ARCHITECTURE.md (design, flows).

## Setup (do this first)
- Linux/CI: use the Nix dev shell (`flake.nix`: JDK 21, Android SDK 37 layout, writes `local.properties`).
  Run Gradle as `nix develop --command ./gradlew ...`. Not verified here (Gradle needs network).
- iOS needs a Mac with Xcode; it cannot be built on Linux. The Xcode project pulls CocoaMQTT as a Swift package.
- Without Nix: JDK 21 (`gradle/gradle-daemon-jvm.properties` pins a Java 21 daemon) and an Android SDK
  via `ANDROID_HOME`. Details: README.md.

## Critical Rules
- **Work in a git worktree on a feature branch and open a PR; never commit to master.** CI runs on PRs
  into `master` (`.gitea/workflows/screenshot-tests.yml`).
- **Never hand-edit golden PNGs** in `androidApp/src/test/screenshots/`. After an intended UI change,
  re-record with `nix develop -c ./gradlew :androidApp:recordRoborazziDebug` and commit the new frames.
  CI compares pixel-exact.
- **Keep the MonkeyTester case in sync with the UI and the feed.** `mt-tests/time-check/01_base_case.txt`
  has the server publish `{"time":"10:22 PM"}` on `mt/system/time`, expects that text, waits with
  `SYSTEM: WAIT`, and uses per-platform mask rectangles for the date line. Header keys (`REINSTALL_APP`,
  `DEVICE`) live in `mt-tests/time-check/INSTRUCTION.txt`; there is no `mt-tests/SETUP.txt` any more.
  Snapshots are per device class under `time-check/snapshots/`.
- **The broker address and topic are constants in `shared/.../time/ServerTime.kt`** (`BROKER_HOST`,
  `BROKER_PORT`, `TIME_TOPIC`), shared by both transports. The payload contract is Esp32-Server
  `docs/server-protocol.md` section 4a (not in this repo). Whether the test server uses the same broker
  host is Unknown.
- **Android and iOS transports must behave alike:** `AndroidServerTimeTransport` (Paho) and
  `iosApp/iosApp/ServerTimeTransportIOS.swift` (CocoaMQTT) both call `onDisconnected()` on any failure and
  retry with back-off (1 s doubling to 30 s) until `stop()`. Change both together.
- **Don't change without re-checking the other side:** the `Shared` framework name (`baseName` in
  `shared/build.gradle.kts`, imported by `iosApp/iosApp/ContentView.swift` and `ServerTimeTransportIOS.swift`),
  `MainViewController(transport)` signature (called from Swift), the Xcode build phase calling
  `:shared:embedAndSignAppleFrameworkForXcode`, the CocoaMQTT package in `project.pbxproj`, `INTERNET`
  permission in the Android manifest, and pins in `gradle/libs.versions.toml`.
- **`.monkeytester/build-*.sh` are a contract with the MonkeyTester viewer** (`MT_OUTPUT` etc.): exit 0
  with a non-empty file at `MT_OUTPUT`, or the build counts as failed. Keep the APK/IPA paths in sync
  with the Gradle config.
- **Shared logic gets tests in `shared/src/commonTest`** using a fake `TimeSource` / fake
  `ServerTimeTransport`; no test may connect to the real broker.
- **Secrets:** none in the repo (the broker is anonymous). Never commit `local.properties`, keystores or
  `keystore.properties` (all gitignored). The `visualTest` build type is signed with the debug key on purpose.
- **Update README.md** when build/test commands or the MonkeyTester scripts change. (Its text still describes
  the template; it does not mention MQTT.)

## Layout
| Path | What |
|---|---|
| `shared/src/commonMain` | `App.kt` (screens, transition, system back), `TimeViewModel.kt`, `time/` (`TimeSource`, `MqttTimeSource`, `ServerTime` constants/parser/transport interfaces, `DateText`), `ui/` (screens, palette, fonts) |
| `shared/src/androidMain/.../time/` | `AndroidServerTimeTransport` (Eclipse Paho) |
| `shared/src/{androidMain,iosMain}` | `expect/actual` platform bits; iOS `MainViewController(transport)` entry |
| `shared/src/commonTest`, `androidHostTest`, `iosTest` | Unit tests (ViewModel, payload parser, `MqttTimeSource`, DateText) |
| `androidApp/` | `MainActivity`, `visualTest` build type, Roborazzi `TransitionFramesTest`, `SystemBackTest` |
| `androidApp/src/test/screenshots/` | Golden transition frames (`show_time_*`, `back_*`) |
| `iosApp/` | Xcode project, SwiftUI wrapper, `ServerTimeTransportIOS.swift` (CocoaMQTT), `ExportOptions.plist` |
| `mt-tests/time-check/` | MonkeyTester case: `INSTRUCTION.txt` (header), `01_base_case.txt` (steps), `snapshots/{android,ios}/<device class>/` |
| `.monkeytester/` | `build-android.sh`, `build-ios.sh` run by the viewer |
| `.gitea/workflows/` | `screenshot-tests.yml` (PR gate), `visual-test-dispatch.yml` (viewer-triggered build) |
| `flake.nix`, `nix/` | Dev shell and Android 37.0 package.xml |
| `design/mockups/` | Source mockups the palette was sampled from |

## Commands
| Purpose | Command | Status |
|---|---|---|
| Unit tests | `nix develop -c ./gradlew :shared:testAndroidHostTest` | not verified |
| Golden check + back test (CI) | `nix develop -c ./gradlew :androidApp:verifyRoborazziDebug :shared:testAndroidHostTest --no-daemon --no-configuration-cache` | from workflow, not verified |
| Re-record goldens | `nix develop -c ./gradlew :androidApp:recordRoborazziDebug` | from workflow comment, not verified |
| Debug APK | `nix develop -c ./gradlew :androidApp:assembleDebug` | from README, not verified |
| Visual-test APK | `nix develop -c ./gradlew :androidApp:assembleVisualTest` | from workflow, not verified |
| iOS tests | `./gradlew :shared:iosSimulatorArm64Test` (Mac only) | from README, not verified |

No lint task is configured that I found. CI failure uploads `androidApp/build/outputs/roborazzi`
(`*_compare.png`). Whether `verifyRoborazziDebug` also runs `SystemBackTest` is Unknown (it is a plain
unit test in `androidApp`, so `:androidApp:testDebugUnitTest` would run it; not verified).

## Keeping documentation up to date
Update the docs in the same change as the code, not in a follow-up:
- **README.md** (for the human: install, setup, usage) when commands, ports, environment variables, configuration, setup steps or user-visible behaviour change.
- **ARCHITECTURE.md** (how the system works) when components, data or control flow, contracts or protocols, storage, auth, key decisions or failure behaviour change.
- **This AGENTS.md** when setup, commands, rules, layout or gotchas change. Do it yourself as part of the change; don't ask whether to.
- In the PR description say which of the three changed, or write "Docs: no change".
- If a doc contradicts the code, the code wins: fix the doc and mention it in the PR.

## Gotchas
- On Linux, building the APK drags in Kotlin/Native iOS tasks; `build-android.sh` excludes
  `:shared:compileKotlinIosArm64` and `:shared:compileKotlinIosSimulatorArm64` with `-x` for that reason.
- Debuggable builds jank the slide transition; the `visualTest` build type (release settings, debug key)
  exists for that. The dispatch workflow uses it, `build-android.sh` uses `assembleDebug`.
- The transition animates on "which screen", not full state (comment in `App.kt`); changing the target
  to the full state restarts the slide when a time arrives mid-animation.
- MQTT failures are silent: the transport reports `onDisconnected()`, the time becomes `null` and the screen
  shows `--:--` (old HTTP behaviour of keeping the last value is gone). No logging.
- The MQTT connect takes a few seconds after the tap, so the MonkeyTester case uses `SYSTEM: WAIT 5` before
  the `time_screen` snapshot. The time is shown exactly as the server sends it (`10:22 PM` in the test).
- Some comments/KDoc still mention mDNS ("no server found yet"); discovery was replaced by the fixed broker.
- System back: `NavigationBackHandler` is enabled only on the time screen; on the landing screen Android
  closes the app. The case leaves the time screen with `MOBILE: SWIPE_BACK`.
- `visual-test-dispatch.yml` mentions a `visual-test.yml` PR workflow that is not in this repo.
