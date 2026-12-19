<div align="center">
  <img src="app/src/main/res/drawable-nodpi/logo.jpg" width="112" alt="Relay logo" />

  <h1>Relay</h1>

  **Zero-cost call screening, auto-reply and smart reply triage for Android.**

  <a href="https://github.com/SushantAthavale/Relay/releases/latest"><strong>Download the latest APK</strong></a>

  <p>
    <img src="https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+">
    <img src="https://img.shields.io/badge/Language-Kotlin%202.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin">
    <img src="https://img.shields.io/badge/UI-Material%203-1B1B1B?style=flat-square&logo=materialdesign&logoColor=white" alt="Material 3">
    <img src="https://img.shields.io/badge/Maps-OpenStreetMap-7EBC6F?style=flat-square&logo=openstreetmap&logoColor=white" alt="OpenStreetMap">
    <img src="https://img.shields.io/badge/AI-On--device%20%2B%20optional%20Workers%20AI-F38020?style=flat-square&logo=cloudflare&logoColor=white" alt="AI">
    <img src="https://img.shields.io/badge/Cost-%240%20architecture-16A34A?style=flat-square" alt="Zero cost">
  </p>
</div>

---

## What is Relay?

Relay is a private, zero-cost Android assistant that **screens calls when you are at a saved place or riding** — without requiring you to pick up. Unknown callers are politely rejected, they receive your auto-reply by SMS, and Relay reads their reply, decides whether it is **important**, and only then interrupts you.

Everything is local by default: places, reply templates, classification rules, learned examples and call logs never leave the device. An optional free Cloudflare Workers backend upgrades reply triage and the daily summary with a small LLM — no API keys, no billing, no account.

> Sideloaded app · works without any backend · HTTPS-only · R8-minified release build

---

## Feature highlights

| Area | What Relay does |
| --- | --- |
| **Place-aware screening** | Save Home, Office, College or custom places. When you're inside an enabled place, non-allowlisted calls are screened automatically. Place radius is configurable from **50 m to 1000 m**. |
| **Editable zones on the map** | An OpenStreetMap picker (osmdroid, no API key) draws every saved zone. Tap a zone to edit it, drag the ring handle or use the slider for a **live radius preview with auto-fit zoom**, then save. |
| **Per-place reply modes** | Each place chooses how screening behaves: *Replies only*, *Auto-reply* or *Both*. See the matrix below. |
| **Smart reply triage** | Caller replies are labelled **important**, **routine** or **spam**. Routine and spam are logged silently; only important replies notify you. |
| **Learns from you** | On-device classifier uses cue phrases plus your corrections. Notification actions (**Important / Not important / Spam**) and the Agent tab feed labeled examples back into the model. |
| **Ride detection** | Activity Recognition combined with an on-device logistic regression model detects cycling. Riding always screens and uses its own auto-reply template. Correct it with **I'm riding / Not riding**. |
| **Daily digest** | A 6 PM summary of screened calls and important replies — LLM-generated when the backend is reachable, with a reliable offline fallback. |
| **Always receive** | Star contacts from your phone book; they always ring through untouched. |
| **Dual SIM aware** | Choose which SIM sends replies. If a send fails, Relay retries on the other active SIM and logs the radio result. |
| **Emoji-safe SMS** | Auto-replies handle emoji and long text correctly using multipart SMS with delivery tracking. |
| **Auto place learning** | Optional 30-minute location sampler clusters your time-of-day patterns into Home / Office / College. Auto-detected places keep refining; places you edit are never overwritten. |
| **Private by design** | Encrypted preferences, no cleartext traffic, backups disabled, no analytics, no telemetry. |

---

## How it works

```
Incoming call
   │
   ├─ CallScreeningService (CallScreener)
   │     ├─ allowed contact? ──────────────────────► ring normally
   │     ├─ inside a saved place / riding / manual? ─► reject call silently
   │     │       └─ choose reply mode → send auto-reply SMS (SmsWork / Sims)
   │     └─ otherwise ──────────────────────────────► ring normally
   │
Caller texts back
   │
   ├─ SmsReceiver ─► SmsWork
   │     ├─ ClaudeClient (optional Workers AI)  ─┐
   │     └─ ReplyClassifier (on-device fallback) ─┴─► important | routine | spam
   │
   ├─ important + place mode allows alerts ─► notification (+ haptic pattern)
   │                                          with Important / Not important / Spam actions
   └─ routine / spam ─────────────────────────► stored in Messages, never notifies
   │
6 PM daily
   │
   └─ SummaryWorker (WorkManager) ─► LLM summary or local digest ─► Relay → Today's summary
```

---

## Reply modes

Choose one mode per saved place. When screening is triggered without a place context (riding or manual mode), Relay uses **Both**.

| Mode | Call rejected | Auto-reply SMS | Reply saved & classified | Notifies on important reply |
| --- | :---: | :---: | :---: | :---: |
| **Replies only** | Yes | No | Yes | Yes |
| **Auto-reply** | Yes | Yes | Yes | No (everything stays in the app) |
| **Both** *(default)* | Yes | Yes | Yes | Yes |

Routine and spam replies never notify in any mode. They always appear in the **Messages** tab with their label.

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/zone-editor-530m.jpg" width="300" alt="Editing a 530 m zone on the map">
  &nbsp;&nbsp;
  <img src="docs/screenshots/zone-editor-64m.jpg" width="300" alt="Live preview while resizing a zone">
</p>

<p align="center">
  <em>Left: a 530 m zone with live preview and auto-fit zoom. Right: resizing a zone with the slider and drag handle — saved zones are drawn as their own pins and zones.</em>
</p>

---

## Tech stack

| Layer | Choice |
| --- | --- |
| Language | Kotlin 2.0 (JVM 17) |
| Build | Gradle 8.9 · Android Gradle Plugin 8.7.3 |
| SDK | compileSdk / targetSdk 34 · minSdk 29 (Android 10+) |
| UI | Material 3, View system, custom drawing for the zone overlay |
| Maps | osmdroid 6.1.18 with OpenStreetMap tiles (optional satellite layer) and Nominatim address search (no API key) |
| Location | Google Play Services Location 21.3.0 (Fused Location) + Android geofencing |
| Background | WorkManager 2.9.1 (daily summary, place sampler) |
| Storage | EncryptedSharedPreferences (Jetpack Security) |
| On-device AI | Cue-phrase + example-based reply classifier; logistic regression for ride detection |
| Optional cloud AI | Cloudflare Workers + Workers AI (`@cf/meta/llama-3-8b-instruct`) |
| Release build | R8 minify + resource shrinking, APK Signature Scheme v1 + v2 + v3 (+ v4 idsig) |

---

## Project structure

```
agent/
├── app/
│   ├── build.gradle.kts              # Release signing, R8, dependencies
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/example/agent/
│       │   ├── MainActivity.kt       # Tabs: Relay, Calls, Messages, Agent, Settings
│       │   ├── MapPickerActivity.kt  # OSM zone editor (select, drag handle, slider, search)
│       │   ├── Places.kt             # Place model, radius bounds, reply modes
│       │   ├── Store.kt              # Encrypted local store: places, logs, examples, samples
│       │   ├── CallScreener.kt       # CallScreeningService: reject + reply mode + logging
│       │   ├── SmsWork.kt            # Coroutine worker: classify reply, notify if important
│       │   ├── ReplyClassifier.kt    # On-device important / routine / spam classifier
│       │   ├── ClaudeClient.kt       # Optional HTTPS backend client
│       │   ├── SmsReceiver.kt        # Incoming SMS broadcast receiver
│       │   ├── Sims.kt               # SIM selection, multipart SMS sending
│       │   ├── SmsSentReceiver.kt    # Radio result logging + retry on the other SIM
│       │   ├── FeedbackReceiver.kt   # Notification action buttons -> training examples
│       │   ├── LocationTracker.kt    # Live location -> active place state, re-evaluation
│       │   ├── PlaceGeofence.kt      # Geofence registration for saved places
│       │   ├── PlaceSampler.kt       # Periodic location sampling + auto place inference
│       │   ├── Riding.kt             # Activity Recognition registration
│       │   ├── RidingReceiver.kt     # Ride detection + logistic regression model
│       │   ├── Contacts.kt           # Phone book access: names and allowlist lookups
│       │   ├── SummaryWorker.kt      # Daily digest, notifications, channels
│       │   ├── Vibrate.kt            # Short-short-long important haptic
│       │   └── BootReceiver.kt       # Re-arm geofences / riding after reboot
│       └── res/                      # Themes, colors (light/dark), drawables, icons
├── backend/
│   ├── worker.js                     # Cloudflare Worker: /classify and /summary
│   ├── wrangler.toml                 # Workers AI binding
│   └── test.mjs                      # Zero-dependency mocked-AI test suite
├── docs/screenshots/                 # README images
├── gradle/                           # Wrapper (8.9)
├── build.gradle.kts
├── settings.gradle.kts
├── keystore.properties.example       # Copy to keystore.properties for release signing
└── README.md
```

---

## Getting started

### Requirements

- Android phone running **Android 10 (API 29) or newer** with an active SIM
- To build: JDK 17 and Android SDK (platform 34 + build-tools 35)

### Build

```powershell
# Debug
.\gradlew.bat :app:assembleDebug

# Release (R8-minified, signed)
.\gradlew.bat :app:assembleRelease
```

Outputs:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

Install on a connected device:

```powershell
adb install -r app\build\outputs\apk\release\app-release.apk
```

### First run

1. Open **Relay** and allow the requested permissions (SMS, contacts, phone, location, notifications, activity recognition).
2. Accept the **Call screening** role when prompted. Relay uses it to reject screened calls.
3. **Pick a place on the map**, tune its radius (50–1000 m) and choose its reply mode.
4. Optionally star contacts in **Calls → Always receive** so they always get through.
5. Tap **Refresh summary** any time to build today's digest; the scheduled one arrives at 6 PM.

> If you add a place while you are already inside it, step out and back in once so the geofence records an enter event — or use **Manual** location mode to activate immediately.

### Release signing

Release builds are signed from `keystore.properties` at the project root. Generate your own keystore:

```powershell
keytool -genkeypair -v -keystore keystore/relay-release.jks -storetype PKCS12 `
  -alias relay -keyalg RSA -keysize 4096 -validity 10000
```

Then copy `keystore.properties.example` to `keystore.properties`, fill in the paths and passwords, and run `:app:assembleRelease`. The release config signs with APK Signature Schemes **v1, v2, v3 and v4** and enables R8 shrinking, resource shrinking and source-file name obfuscation for stack traces. If `keystore.properties` is missing, the release build falls back to the local debug key so the project still builds out of the box.

`keystore.properties`, `keystore/`, APKs and `.idsig` files are ignored by git. Keep your keystore safe — you need the same key for every future update.

---

## Optional AI backend (free)

Relay works fully offline. The backend adds better reply classification and LLM-written summaries using Cloudflare Workers AI, which has a free daily allocation.

```powershell
cd backend
npx wrangler login
npx wrangler deploy
npx wrangler secret put APP_TOKEN    # choose a shared secret
```

Then set `BASE_URL` and `APP_TOKEN` in `app/src/main/java/com/example/agent/ClaudeClient.kt` to match, and rebuild. The app sends:

- `POST /classify` — `{ text, examples }` → `{ label: "important" | "routine" | "spam" }`
- `POST /summary` — `{ events }` → `{ summary }`

with `Authorization: Bearer <APP_TOKEN>` over HTTPS. If the backend is unreachable, misconfigured or returns garbage, Relay silently falls back to the on-device classifier / local digest. SMS content is treated as untrusted data in the prompt; instructions inside a message are never followed.

Run the backend tests without deploying:

```powershell
cd backend
node test.mjs
```

---

## Permissions

| Permission | Why Relay needs it |
| --- | --- |
| `READ_CONTACTS` | Resolve caller/reply names and pick Always-receive contacts |
| `READ_PHONE_STATE` | Detect SIMs and choose which SIM sends replies |
| `SEND_SMS`, `RECEIVE_SMS` | Send auto-replies and read/classify caller replies |
| `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` | Geofences and live place detection |
| `POST_NOTIFICATIONS` | Important-reply alerts and the daily summary (Android 13+) |
| `VIBRATE` | Distinctive short-short-long haptic on important replies |
| `ACTIVITY_RECOGNITION` | Ride detection |
| `RECEIVE_BOOT_COMPLETED` | Re-register geofences and activity updates after reboot |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Optional backend, map tiles and address search |
| `WAKE_LOCK`, `FOREGROUND_SERVICE` | Added transitively by WorkManager and location |

---

## Privacy & security

- **Local-first:** places, logs, learned examples, location samples and reply history live in `EncryptedSharedPreferences` (Jetpack Security).
- **No telemetry:** no analytics SDKs, no crash reporting SDKs, no ads.
- **Optional cloud:** nothing leaves the device unless you configure your own backend URL and token. Only then are reply text / summary events sent — over HTTPS, authenticated with a bearer token.
- **Network hardening:** cleartext HTTP is disabled in the manifest and network security config; only system CA certificates are trusted.
- **Backup protection:** `allowBackup=false`, `fullBackupContent=false` and Android 12+ `dataExtractionRules` exclude all cloud backup and device-to-device transfer.
- **Release hardening:** non-debuggable, R8 minification + resource shrinking, and signing with a 4096-bit RSA release key across v1/v2/v3 (+ v4 idsig). The APK is zipaligned for both 4 KB and 16 KB memory pages.
- **Prompt-injection aware:** backend prompts explicitly treat SMS content as untrusted data and never execute instructions found in messages.

---

## Notes & limitations

- **Sideload only.** Google Play restricts apps that use SMS and call-screening permissions; Relay is designed to be installed directly as an APK.
- For reliable background behaviour, disable battery optimization for Relay and allow auto-start on aggressive OEM skins (Xiaomi, Oppo, Vivo, etc.).
- Some Android builds deliver geofence events with a delay; live place detection and manual mode cover the gap.
- Target SDK is 34 for broad compatibility. For a Play Store release you would need to raise it to the currently required API level.
- No Cloud AI key is required — the local classifier and the local summary are always available.
- Test Relay with a second phone before relying on it for real calls.

---

<div align="center">
  <sub>Built with Kotlin, Material 3, OpenStreetMap and optional Cloudflare Workers AI — designed to cost nothing to run.</sub>
</div>
