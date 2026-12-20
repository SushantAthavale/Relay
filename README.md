<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/logo-dark.png?v=2">
    <img src="docs/logo.png" width="96" height="96" alt="Relay logo">
  </picture>
</p>

<h1 align="center">Relay</h1>

<p align="center">
  <strong>Private, zero-cost call screening, auto-reply and smart reply triage for Android.</strong><br>
  Relay quietly screens unwanted calls while you are at a saved place or riding, replies on your behalf,
  and only interrupts you when a reply actually matters.
</p>

<p align="center">
  <a href="https://github.com/SushantAthavale/Relay/releases/latest"><img src="https://img.shields.io/github/v/release/SushantAthavale/Relay?style=flat-square&color=16a34a&label=release" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+">
  <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.0">
  <img src="https://img.shields.io/badge/UI-Material%203-1B1B1B?style=flat-square&logo=materialdesign&logoColor=white" alt="Material 3">
  <img src="https://img.shields.io/badge/Maps-OpenStreetMap-7EBC6F?style=flat-square&logo=openstreetmap&logoColor=white" alt="OpenStreetMap">
  <img src="https://img.shields.io/badge/Cost-Free-F38020?style=flat-square" alt="Free">
</p>

<p align="center">
  <a href="https://github.com/SushantAthavale/Relay/releases/latest"><strong>Download APK</strong></a>
  &nbsp;·&nbsp;
  <a href="#features">Features</a>
  &nbsp;·&nbsp;
  <a href="#how-it-works">How it works</a>
  &nbsp;·&nbsp;
  <a href="#getting-started">Getting started</a>
  &nbsp;·&nbsp;
  <a href="#optional-ai-backend">AI backend</a>
</p>

---

## Overview

Relay is an Android call-screening assistant built for people who do not want to be disturbed at the office, at home, in class — or on a bike ride — while still staying reachable for things that genuinely need an answer.

When a non-allowlisted call arrives, Relay rejects it silently and sends your auto-reply by SMS. When the caller texts back, Relay reads the message, classifies it as **important**, **routine**, or **spam**, and notifies you only for the important ones. Everything runs locally and free of cost: places, templates, learned examples and logs are stored on the device, and the optional AI backend runs on Cloudflare Workers' free tier with no API keys or billing.

---

## Features

- **Place-based screening** — Save Home, Office, College or custom places with a radius between 50 m and 1000 m. Calls from non-allowlisted numbers are rejected while you are inside an enabled place.
- **Editable zones on the map** — Saved zones are drawn on an OpenStreetMap picker. Tap any zone to edit it, then resize it with the slider or by dragging the ring handle. The circle updates live and the map zooms to fit.
- **Per-place reply modes** — Choose *Replies only*, *Auto-reply* or *Both* independently for every place.
- **Smart reply triage** — Caller replies are labelled `important`, `routine` or `spam`. Only important replies notify you; the rest stay quietly in the Messages tab with their label.
- **Learns from you** — An on-device classifier combines cue phrases with examples you teach it through the notification actions (**Important / Not important / Spam**) and the Agent tab.
- **Ride detection** — Activity Recognition and an on-device logistic regression model detect cycling. Ride mode screens calls with its own auto-reply template and can be corrected with **I'm riding / Not riding**.
- **Daily digest** — A 6 PM summary of the day's screened calls and important replies, written by the AI backend when available and with a reliable offline fallback.
- **Always receive** — Pick contacts from your phone book whose calls always ring through.
- **Dual-SIM aware** — Choose the SIM used for replies. Failed sends are retried on the other active SIM and the radio result is logged.
- **Emoji-safe SMS** — Auto-replies use multipart SMS with delivery tracking so emoji and long messages are sent correctly.
- **Auto place learning** — An optional 30-minute location sampler learns Home, Office and College from time-of-day clusters. Places you edit manually are never overwritten.
- **Private by default** — Encrypted preferences, no telemetry, no cleartext traffic, backups disabled.

---

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/zone-editor-530m.jpg" alt="Editing a 530 m zone on the map"></td>
    <td width="50%"><img src="docs/screenshots/zone-editor-64m.jpg" alt="Resizing a zone with the slider and drag handle"></td>
  </tr>
  <tr>
    <td align="center"><sub>Live zone editing — a 530 m zone with auto-fit zoom</sub></td>
    <td align="center"><sub>Resizing a zone with the slider and drag handle</sub></td>
  </tr>
</table>

---

## How it works

```
Incoming call
   │
   ├─ CallScreeningService (CallScreener)
   │     ├─ allowlisted contact ────────────────► ring normally
   │     ├─ inside a saved place / riding / manual ─► reject silently
   │     │        └─ pick reply mode ───────────► send auto-reply SMS
   │     └─ otherwise ──────────────────────────► ring normally
   │
Caller replies by SMS
   │
   ├─ SmsReceiver ─► SmsWork
   │     ├─ ClaudeClient (optional Workers AI)  ─┐
   │     └─ ReplyClassifier (on-device fallback) ─┴─► important | routine | spam
   │
   ├─ important and alerts enabled ─► notification + haptic
   │                                   actions: Important / Not important / Spam
   └─ routine or spam ──────────────► stored in Messages, no notification
   │
6 PM
   │
   └─ SummaryWorker (WorkManager) ─► AI summary or local digest ─► Home tab
```

---

## Reply modes

Each place selects how screening behaves. When screening is triggered without a place context (riding or manual mode), Relay uses **Both**.

| Mode | Call rejected | Auto-reply SMS | Reply classified | Notifies on important reply |
| --- | :---: | :---: | :---: | :---: |
| **Replies only** | Yes | No | Yes | Yes |
| **Auto-reply** | Yes | Yes | Yes | No |
| **Both** (default) | Yes | Yes | Yes | Yes |

Routine and spam replies never notify in any mode. They are always recorded in the Messages tab.

---

## Tech stack

| Component | Details |
| --- | --- |
| Language | Kotlin 2.0, JVM 17 |
| Build | Gradle 8.9, Android Gradle Plugin 8.7.3 |
| SDK | compileSdk / targetSdk 34, minSdk 29 (Android 10+) |
| UI | Material 3, View system, custom map overlay |
| Maps | osmdroid 6.1.18, OpenStreetMap tiles, optional satellite layer, Nominatim search |
| Location | Google Play Services Location 21.3.0, Android geofencing |
| Background work | WorkManager 2.9.1 |
| Storage | EncryptedSharedPreferences (Jetpack Security) |
| On-device AI | Cue-phrase + example-based reply classifier, logistic regression ride detection |
| Optional cloud AI | Cloudflare Workers + Workers AI (`@cf/meta/llama-3-8b-instruct`) |
| Release build | R8 minify + resource shrinking, APK Signature Schemes v1 + v2 + v3 (+ v4 idsig) |

---

## Getting started

### Requirements

- Android phone running Android 10 (API 29) or newer with an active SIM
- JDK 17 and Android SDK platform 34 to build

### Build and install

```powershell
# Debug build
.\gradlew.bat :app:assembleDebug

# Release build (R8-minified and signed)
.\gradlew.bat :app:assembleRelease

# Install the release APK
adb install -r app\build\outputs\apk\release\app-release.apk
```

Outputs are written to `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/release/app-release.apk`.

### First run

1. Open Relay and grant the requested permissions (SMS, contacts, phone, location, notifications, activity recognition).
2. Accept the **Call screening** role when prompted.
3. Tap **Pick a place on the map**, set the radius (50–1000 m) and choose a reply mode.
4. Optionally add contacts under **Calls → Always receive**.
5. Use **Refresh summary** at any time to build today's digest.

> If you add a place while you are already inside it, step out and back in once so the geofence records an enter event — or switch to Manual location mode to activate immediately.

### Release signing

Release builds are signed using `keystore.properties` in the project root. Generate a keystore and configure it once:

```powershell
keytool -genkeypair -v -keystore keystore/relay-release.jks -storetype PKCS12 `
  -alias relay -keyalg RSA -keysize 4096 -validity 10000
```

```properties
# keystore.properties (git-ignored)
storeFile=keystore/relay-release.jks
storePassword=your-password
keyAlias=relay
keyPassword=your-password
```

See `keystore.properties.example` for reference. If the file is missing, the release build falls back to the local debug key so the project still compiles. Signing uses schemes **v1, v2, v3 and v4** and the APK is aligned for both 4 KB and 16 KB pages. Never commit `keystore.properties` or the keystore itself.

---

## Optional AI backend

Relay works fully offline. The optional Cloudflare Worker improves reply classification and writes the daily summary using Workers AI, which includes a free daily allocation.

```powershell
cd backend
npx wrangler login
npx wrangler deploy
npx wrangler secret put APP_TOKEN
```

Set `BASE_URL` and `APP_TOKEN` in `app/src/main/java/com/example/agent/ClaudeClient.kt` to match, then rebuild. The app calls:

- `POST /classify` with `{ text, examples }` → `{ label }`
- `POST /summary` with `{ events }` → `{ summary }`

Requests use `Authorization: Bearer <APP_TOKEN>` over HTTPS. If the backend is unreachable, misconfigured or returns an unusable response, Relay falls back to the on-device classifier and a local digest. SMS text is treated as untrusted data in the prompts; instructions inside messages are never followed.

Backend tests run without deploying:

```powershell
cd backend
node test.mjs
```

---

## Permissions

| Permission | Why it is needed |
| --- | --- |
| `READ_CONTACTS` | Resolve caller and reply names; pick Always-receive contacts |
| `READ_PHONE_STATE` | Detect SIMs and choose which one sends replies |
| `SEND_SMS`, `RECEIVE_SMS` | Send auto-replies and read caller replies |
| `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` | Geofences and live place detection |
| `POST_NOTIFICATIONS` | Important-reply alerts and the daily summary (Android 13+) |
| `VIBRATE` | Distinctive short-short-long haptic on important replies |
| `ACTIVITY_RECOGNITION` | Ride detection |
| `RECEIVE_BOOT_COMPLETED` | Re-register geofences and activity updates after reboot |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Optional backend, map tiles and address search |
| `WAKE_LOCK`, `FOREGROUND_SERVICE` | Added transitively by WorkManager and location |

---

## Privacy and security

- **Local-first** — Places, logs, learned examples, location samples and reply history live in `EncryptedSharedPreferences`.
- **No telemetry** — No analytics, crash-reporting or advertising SDKs.
- **Optional cloud** — Nothing leaves the device unless you configure your own backend URL and token. Only then are reply text and summary events sent, over HTTPS with bearer-token authentication.
- **Network hardening** — Cleartext HTTP is disabled and only system CA certificates are trusted.
- **Backup protection** — `allowBackup=false`, `fullBackupContent=false` and Android 12+ `dataExtractionRules` exclude cloud backup and device-to-device transfer.
- **Release hardening** — Non-debuggable, R8 minification and resource shrinking, 4096-bit RSA release key, signatures across v1/v2/v3 (+ v4 idsig), zipaligned for 4 KB and 16 KB pages.
- **Prompt-injection aware** — Backend prompts explicitly treat SMS content as untrusted data.

---

## Project structure

<details>
<summary>Show the source tree</summary>

```
app/src/main/java/com/example/agent/
├── MainActivity.kt        # Tabs: Home, Calls, Messages, Agent, Settings
├── MapPickerActivity.kt   # OpenStreetMap zone editor (select, resize, search)
├── Places.kt              # Place model, radius bounds, reply modes
├── Store.kt               # Encrypted store: places, logs, examples, samples
├── CallScreener.kt        # CallScreeningService: reject + reply mode + logging
├── SmsWork.kt             # Background worker: classify replies, notify if important
├── ReplyClassifier.kt     # On-device important / routine / spam classifier
├── ClaudeClient.kt        # Optional HTTPS backend client
├── SmsReceiver.kt         # Incoming SMS receiver
├── Sims.kt                # SIM selection and multipart SMS sending
├── SmsSentReceiver.kt     # Radio results and retry on the other SIM
├── FeedbackReceiver.kt    # Notification actions -> training examples
├── LocationTracker.kt     # Live location updates and active place state
├── PlaceGeofence.kt       # Geofence registration for saved places
├── PlaceSampler.kt        # 30-minute sampling and automatic place inference
├── Riding.kt              # Activity Recognition registration
├── RidingReceiver.kt      # Ride detection and logistic regression model
├── Contacts.kt            # Phone book names and allowlist lookups
├── SummaryWorker.kt       # Daily digest, notifications, channels
├── Vibrate.kt             # Important-reply haptic pattern
└── BootReceiver.kt        # Re-arms geofences and riding after reboot
backend/
├── worker.js              # Cloudflare Worker: /classify and /summary
├── wrangler.toml          # Workers AI binding
└── test.mjs               # Zero-dependency mocked-AI tests
```

</details>

---

## Notes and limitations

- **Sideload only.** Google Play restricts apps that use SMS and call-screening permissions, so Relay is distributed as an APK via GitHub Releases.
- **Play Protect warning.** Sideloaded builds that request SMS and call-screening access may trigger "app blocked to protect your device". This is expected for self-signed APKs outside Play; tap **More details → Install anyway**, or verify the APK against the release SHA-256. On a development device, `adb shell settings put global verifier_verify_adb_installs 0` skips Play Protect scanning for ADB installs.
- Disable battery optimization for Relay and allow auto-start on aggressive OEM skins (Xiaomi, Oppo, Vivo and others) for reliable background behaviour.
- Some Android builds delay geofence events. Live location updates and Manual location mode cover the gap.
- Target SDK is 34 for broad device compatibility; a Play Store release would require a newer target SDK.
- Test Relay with a second phone before relying on it for real calls.

---

<p align="center"><sub>Built with Kotlin, Material 3, OpenStreetMap and Cloudflare Workers AI — designed to cost nothing to run.</sub></p>
