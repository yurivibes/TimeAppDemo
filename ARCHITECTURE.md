# Architecture

TimeAppDemo is a small Kotlin Multiplatform app with Compose Multiplatform UI shared by Android and iOS.
It has two screens. The landing screen has a button. The time screen shows the time text that the MonkeyTester
server publishes over MQTT, plus today's date from the device clock. The app connects to the broker only while the
time screen is open. It is a demo and a fixture for MonkeyTester visual tests, not a product. Setup and usage are in
[README.md](README.md); agent rules are in [AGENTS.md](AGENTS.md).

## Where it fits

```
  MonkeyTester (viewer, runner)            Gitea CI
   │  builds via .monkeytester/*.sh         │  .gitea/workflows/*
   │  drives device; ESP32-SERVER mock      │  (PR: Roborazzi goldens + unit tests)
   │  publishes mt/system/time              │
   ▼                                         ▼
 ┌───────────────────────────┐  MQTT 3.1.1 over TCP  ┌────────────────────────────────┐
 │ TimeAppDemo (Android/iOS) │ ────────────────────▶ │ MQTT broker                    │
 │ subscribes, QoS 0         │ ◀──────────────────── │ www.monkeytester.pro:1883      │
 └───────────────────────────┘  {"time":"10:22 PM"}  │ (anonymous, no TLS)            │
                                (retained, ~1/s)      └────────────────────────────────┘
```
Nothing calls the app except a human or MonkeyTester (through the device UI). The app calls only the broker.
The broker feed is defined by the Esp32-Server project (`docs/server-protocol.md`, section 4a, per a comment in
`ServerTime.kt`); that document is not in this repo and was not read. The app never publishes.
In the device test, the `ESP32-SERVER: expect` block in `01_base_case.txt` makes the server publish
`{"time":"10:22 PM"}` on `mt/system/time`. Unknown: whether the test server publishes to the same broker host that
the app hard-codes, and how the `ESP32-SERVER` step works internally.

## Components

```
 androidApp (MainActivity) ─ MqttTimeSource(AndroidServerTimeTransport) ─┐
                                                                         ├─▶ App(timeSource) ─▶ TimeViewModel
 iosApp (ContentView) ─ MainViewController(ServerTimeTransportIOS()) ────┘         │ StateFlow<AppState>
   (Swift, CocoaMQTT)     builds MqttTimeSource                                      ▼
                                                                        AppContent ◀── state
 TimeViewModel ─▶ TimeSource.times(): Flow<String?>                      ├─ LandingScreen
   MqttTimeSource ─▶ ServerTimeTransport (platform) ─▶ broker            └─ TimeScreen (Arrow, Palette, Typography)
```

| File / module | Responsibility |
|---|---|
| `shared/.../App.kt` | `App(timeSource)` builds the ViewModel; `App(viewModel)` collects `state`; `AppContent` is stateless, picks the screen, runs the slide transition (`TRANSITION_MS = 300`) and installs `NavigationBackHandler` (system back, enabled only on the time screen) |
| `shared/.../TimeViewModel.kt` | `AppState` (`Landing`, `ShowingTime(time: String?, date)`); `showTime()` starts collecting `timeSource.times()`, `back()` cancels it |
| `shared/.../time/TimeSource.kt` | `fun interface TimeSource { fun times(): Flow<String?> }`; collecting starts the connection, cancelling stops it; `null` = no time to show |
| `shared/.../time/MqttTimeSource.kt` | `TimeSource` on top of a `ServerTimeTransport`: emits `null` first, then parsed payloads; `null` again on disconnect; `conflate().distinctUntilChanged()`; `transport.stop()` on cancel |
| `shared/.../time/ServerTime.kt` | Constants (`BROKER_HOST`, `BROKER_PORT = 1883`, `TIME_TOPIC = mt/system/time`, keep-alive 30 s, retry 1 s doubling to 30 s), `parseTimePayload`, and the `ServerTimeTransport` / `ServerTimeListener` interfaces |
| `shared/src/androidMain/.../time/AndroidServerTimeTransport.kt` | Eclipse Paho (`org.eclipse.paho.client.mqttv3` 1.2.5) transport on one `HandlerThread`; own back-off, `generation` counter drops stale callbacks |
| `iosApp/iosApp/ServerTimeTransportIOS.swift` | CocoaMQTT transport (Swift Package, `>= 2.4.2`), same logic on a `DispatchQueue`; passed to `MainViewController` from `ContentView.swift` |
| `shared/.../time/DateText.kt` | Formats `Saturday, November 14` from the device clock and time zone |
| `shared/.../ui/*` | Composables and style constants (colours sampled from mockups; Space Grotesk font in `composeResources/font`); `NO_TIME = "--:--"` |
| `shared/.../Platform*.kt`, `Typography.{android,ios}.kt` | `expect/actual` platform bits |
| `shared/src/iosMain/.../MainViewController.kt` | `MainViewController(transport)` = `ComposeUIViewController { App(MqttTimeSource(transport)) }` for Swift |
| `androidApp` | `MainActivity` (lazy `MqttTimeSource(AndroidServerTimeTransport())`); `visualTest` build type; Roborazzi `TransitionFramesTest`; `SystemBackTest` |
| `iosApp` | SwiftUI `ContentView` wraps the Compose view; Xcode build phase builds the `Shared` static framework through Gradle; CocoaMQTT package |
| `mt-tests/time-check` | MonkeyTester case: header (`REINSTALL_APP`, `DEVICE` lines) in `INSTRUCTION.txt`; steps in `01_base_case.txt`; reference snapshots `initial_screen`, `time_screen`, `back_to_start` per device class |

## Data and control flow

**Open the time screen**
1. The user taps the button on `LandingScreen`; `onShowTime` calls `TimeViewModel.showTime()` (ignored if already showing).
2. State becomes `ShowingTime(time = null, date = today)` at once, so the slide starts without waiting for the network.
3. A coroutine in `viewModelScope` collects `timeSource.times()`. Collecting starts `MqttTimeSource`, which emits `null` and calls `transport.start(listener)`.
4. The transport connects to `tcp://www.monkeytester.pro:1883` (MQTT 3.1.1, clean session, random client id `timeappdemo-<uuid>`, keep-alive 30 s, 10 s connect timeout) and subscribes to `mt/system/time` at QoS 0. The topic is retained, so the last value arrives right after the subscribe.
5. Each message goes to `parseTimePayload`: a JSON object with a non-blank string `time` gives that string unchanged (`"10:22 PM"` is shown as sent); an empty payload, bad JSON, a non-string or blank `time` gives `null`.
6. Each emission updates `ShowingTime(time, date)`; the date is re-read from the device clock each time. While `time` is `null` the screen shows `--:--`. Unlike the old HTTP polling, a `null` replaces the shown time (the last value is not kept).

**Back** (Back button on the screen, or the system back gesture / Back key on Android, edge swipe on iOS)
1. `NavigationBackHandler` is enabled only while the state is `ShowingTime`; on the landing screen Android handles back itself and closes the app.
2. `back()` cancels the collection; `awaitClose` calls `transport.stop()`, which drops the listener and closes the MQTT client. State becomes `Landing`.
3. `AppContent` keeps the last `ShowingTime` state so the time screen keeps its texts while it slides out to the right.

**Reconnect**: on connect failure, lost connection or subscribe failure the transport calls `onDisconnected()` (the screen shows `--:--`), closes the client and retries after 1 s, 2 s, 4 s ... up to 30 s. The delay resets to 1 s after a successful subscribe (Android) or accepted connect ack (iOS).

**Storage and auth**: none. State is in memory only. Anonymous, unencrypted MQTT; no credentials, no persistence.

**Test flows**
- Unit tests (`shared/src/commonTest`): `TimeViewModelTest` (fake source, test dispatcher), `ParseTimePayloadTest` and `MqttTimeSourceTest` in `time/ServerTimeTest.kt` (fake transport), `DateTextTest`. The transports themselves (Paho, CocoaMQTT) have no tests.
- `androidApp` Robolectric tests: `TransitionFramesTest` renders the transition at 0/25/50/75/100 % on a paused Compose clock and compares with goldens in `androidApp/src/test/screenshots`; `SystemBackTest` checks the back handler on both screens.
- Device tests: MonkeyTester builds with `.monkeytester/build-*.sh` or the dispatch workflow. The case `time-check` snapshots `initial_screen`, has the server publish the time, taps `Button`, waits 5 s (`SYSTEM: WAIT 5`) for the MQTT connect, snapshots `time_screen` (per platform date-line mask), verifies `10:22 PM`, leaves with `MOBILE: SWIPE_BACK`, waits 2 s and snapshots `back_to_start`. Android baselines were re-recorded; whether the iOS baselines match the MQTT build is Unknown.

## Key decisions
- **Show the screen first, connect after.** State changes before the first message. Why: the slide must not wait on the network. Tradeoff: the time screen briefly shows `--:--`.
- **Animate on "which screen", not on full state** (`App.kt` comment). Why: targeting the whole state restarted the transition when a time arrived mid-slide and the landing screen vanished. Tradeoff: `AppContent` needs the `lastTimeState` workaround for the exit slide.
- **MQTT push instead of HTTP polling** (commits "Read the server's time over MQTT", "Connect to the MQTT broker at www.monkeytester.pro:1883 instead of mDNS discovery"). The server publishes a retained message about once a second, so the app shows a time at once and needs no request loop. History: first version discovered the broker through mDNS (still named in some comments and in the `TimeSource` KDoc: "no server found yet"); now the broker host and port are constants in `ServerTime.kt`. Tradeoff: the app needs internet access to that host; it no longer works on the hub's LAN address alone.
- **`TimeSource` = `Flow<String?>`, transport behind an interface.** Why: the ViewModel and parsing are common code and unit-testable with fakes; only the socket code is per platform (Paho on Android, CocoaMQTT written in Swift on iOS, handed to Kotlin via `MainViewController(transport)`). Tradeoff: two transport implementations to keep in step (same back-off, same generation guard).
- **Own reconnect back-off, library auto-reconnect off** (`isAutomaticReconnect = false`, `autoReconnect = false`). Why: one place decides when `onDisconnected()` fires and when to retry.
- **Connect only while the time screen is open.** `MainActivity` creates the source lazily; leaving the screen cancels the flow and disconnects.
- **Time shown exactly as sent.** No client-side formatting; `10:22 PM` vs `10:22PM` depends on the server (KDoc examples say `10:22PM`, the test sends `10:22 PM`).
- **System back through `NavigationBackHandler`** (navigationevent-compose) in common code, so Android back gesture and iOS edge swipe share one path.
- **`visualTest` build type** = release settings signed with the debug key (comment in `androidApp/build.gradle.kts`): frame timing close to users', installable by CI.
- **Golden frames in git** (Roborazzi) gate every PR to `master`; exact pixel match makes UI changes explicit.
- **Nix dev shell** with a hand-built Android SDK layout so Gradle works reproducibly on the Linux runner.

## Failure modes and operations
- **Broker unreachable, DNS failure, no internet, or server publishes nothing:** the transport reports `onDisconnected()`; the screen shows `--:--` and the app retries with back-off up to every 30 s. Nothing is shown to the user besides the placeholder. If the broker is up but nothing is retained, the screen stays on `--:--` with no error. Nothing is logged in the code that was read.
- **Server clears the retained message** (empty payload) or sends malformed JSON: `parseTimePayload` returns `null`, the screen shows `--:--`.
- **Connect takes seconds on a fresh start:** the MonkeyTester case waits 5 s before the `time_screen` snapshot; a slower connect makes that snapshot differ.
- **iOS ATS / local network:** `Info.plist` only sets `NSAllowsLocalNetworking`; no local-network usage description exists any more. Unknown: whether iOS blocks or prompts for raw TCP to the public broker; not tested here.
- **Android:** the manifest has only the `INTERNET` permission; `usesCleartextTraffic` is no longer set (MQTT is raw TCP, not HTTP).
- **Build failures in MonkeyTester:** the scripts exit non-zero if the SDK or APK/IPA is missing; the viewer then shows the tests as Unavailable (README).
- **CI golden mismatch:** job fails and uploads `androidApp/build/outputs/roborazzi` (`*_compare.png`).
- **State and reset:** no app state survives a restart. Reset the build with `./gradlew clean`; Nix writes `local.properties`, which can be deleted.

## Constraints and extension points
- **New data on the time screen:** add a field to `AppState.ShowingTime`, fill it from the flow in `TimeViewModel`, render it in `ui/TimeScreen.kt`. Update ViewModel tests and re-record goldens.
- **Another data source or broker:** implement `TimeSource` (a `fun interface`) and pass it to `App(timeSource)`; for another broker change the constants in `ServerTime.kt` and update the MonkeyTester case. A new topic or payload shape goes through `parseTimePayload` and both transports (they filter on `TIME_TOPIC`).
- **Changing a transport:** change Android and iOS together; both promise `onDisconnected()` on any failure and retry until `stop()`.
- **New platform code:** add `expect` in `commonMain`, `actual` in `androidMain` and `iosMain`.
- **New screen:** extend the `AnimatedContent` target in `AppContent` carefully; the transition is covered by goldens.
- **MonkeyTester case:** `mt-tests/SETUP.txt` was removed; header keys live in `time-check/INSTRUCTION.txt`. Steps use `SYSTEM: WAIT`, not `WAIT:`.
- **Don't touch without re-checking:** goldens by hand, the Xcode build phase calling `embedAndSignAppleFrameworkForXcode`, the `Shared` framework name (`baseName`, imported by `ContentView.swift` and `ServerTimeTransportIOS.swift`), the CocoaMQTT package reference in `project.pbxproj`, version pins in `libs.versions.toml`.
- **Unknown:** whether the desktop/JVM target mentioned in the README template is ever intended (no target exists in `shared/build.gradle.kts`).
