# RideLink

**Translating an Idea into a Tangible Outcome** — A unified, dual-role Android application that repurposes a spare Android phone into a dedicated handlebar navigation, Bluetooth call-control, and delivery-rider HUD connected to a primary pocket phone.

---

## Why This Exists (The Problem)

Two-wheeler riders—especially delivery partners using apps such as Swiggy—rely continuously on turn-by-turn navigation, voice calls, and delivery workflow updates. Mounting a primary personal smartphone directly onto a motorcycle or scooter handlebar creates several practical issues:

1. **Camera Hardware Damage from Vehicle Vibration:** Sustained high-frequency handlebar vibrations can degrade or damage smartphone Optical Image Stabilization (OIS) and autofocus hardware.
2. **Heavy Battery Drain on the Primary Phone:** Running GPS, cellular data, a bright always-on screen, maps, and delivery apps simultaneously drains the primary device quickly during long rides.
3. **Unsafe & Awkward Access While Riding:** Pulling a primary phone out of a pocket while wearing gloves to inspect turns, answer/mute calls, or advance delivery stages is slow and distracting.
4. **Cost of Dedicated Hardware / Extra Data Plans:** Dedicated handlebar smart displays are expensive, and running a second phone independently normally requires an extra SIM card and data plan.

**Solution:** Keep the primary phone safely in a pocket (screen off, camera protected, battery conserved) in **Companion** mode, and mount an older spare Android phone on the handlebar in **Main Display** mode—bridged over Bluetooth Classic SPP with built-in offline map tiles and road routing.

---

## Architecture & Key Features

RideLink (`com.ridelink.app`, Kotlin, `minSdk 26` / `targetSdk 34`) ships as a single unified APK (`app` + `shared` modules) installed on both devices, with a first-launch role selector (`RoleSelectorActivity`).

### 1. Companion (Pocket Phone)
- **High-Accuracy GPS Streaming (`CompanionBtService.kt`):** Streams Fused Location (`Priority.PRIORITY_HIGH_ACCURACY`, 800 ms) over Bluetooth Classic SPP to the handlebar unit.
- **Link Parsing & Dual Online/Offline Routing (`RouteFetcher.kt`, `OfflineRouter.kt`):** Parses shared Google Maps single-stop and multi-stop links (`/maps/dir/...`, `geo:`, `maps.app.goo.gl`) and generates routes via OSRM or offline BRouter `.rd5` segments (`brouter-1.7.10-ro.jar`).
- **Turn-by-Turn & Call Control Bridge (`RideLinkNotificationListener.kt`, `CallController.kt`):** Forwards navigation cues and exposes remote answer, end, mute, speaker/Bluetooth audio route toggles, and optional auto-answer without disrupting Bluetooth headset/helmet audio.
- **Delivery Partner Automation (`SwiggyAccessibilityService.kt`):** Monitors the Swiggy Partner app (`in.swiggy.deliveryapp`) and its notifications, detects delivery stages (`ACCEPT`, `REACHED_PICKUP`, `PICKED_UP`, `REACHED_CUSTOMER`, `DELIVERED`), mirrors active order cards to the handlebar screen, auto-clears inactive orders, and enables remote accept/reject/stage-advance actions.

### 2. Main Display (Handlebar Spare Phone)
- **3D Navigation HUD (`MainDisplayActivity.kt`):** MapLibre OpenGL (`11.8.0`) 45° 3D tilted navigation view with travel-direction heading lock, free pan/rotate/tilt + re-center, dynamic speed/turn zoom, live `km/h` badge, and thumb-reach controls.
- **Glove-Friendly Call & Order Controls (`SwipeDismissLayout.kt`):** Compact call HUD with live speaker, Bluetooth, phone, and mic icons, an inline glass options panel, and slide-to-close order cards.
- **In-App Offline Maps & Routing Downloader (`OfflineMapsActivity.kt`, `IndianStatesCatalog.kt`):** Pick any location by search, GPS, or map tap with a `5–80 km` radius—or multi-select Indian States & UTs—to preview sizes and cache both MapLibre map tiles and matching BRouter `.rd5` routing segments for SIM-free / offline handlebar operation.

### 3. Shared Bluetooth Protocol (`shared` module — `RideLinkProtocol.kt`)
- JSON-over-Bluetooth-Classic-SPP (`RideLinkConstants.SPP_UUID`) carrying `GpsSync`, `NavUpdate`, `RoutePolyline`, `CallEvent`, `CallAudioState`, `SwiggyOrder`, `RemoteAction`, and `AutoAnswerSync` packets.

---

## Project Structure

```text
.
├── app/
│   ├── libs/brouter-1.7.10-ro.jar              # Offline routing engine
│   └── src/main/
│       ├── assets/brouter/profiles2/           # BRouter routing profiles (moped, car-fast)
│       ├── java/com/ridelink/app/
│       │   ├── RoleSelectorActivity.kt         # First-launch Companion / Main Display selector
│       │   ├── CompanionActivity.kt            # Pocket-phone hub UI
│       │   ├── CompanionBtService.kt           # Fused GPS & Bluetooth SPP client
│       │   ├── MainDisplayActivity.kt          # 45° 3D MapLibre handlebar HUD
│       │   ├── DisplayBtServerService.kt       # Bluetooth SPP server on handlebar unit
│       │   ├── CallController.kt               # Multi-fallback call & audio routing control
│       │   ├── RideLinkNotificationListener.kt # Nav, call & order notification parser
│       │   ├── SwiggyAccessibilityService.kt   # Delivery stage detection & remote actions
│       │   ├── RouteFetcher.kt / OfflineRouter.kt # OSRM + BRouter offline routing
│       │   ├── OfflineMapsActivity.kt          # Radius & state-based offline map/routing downloader
│       │   └── SwipeDismissLayout.kt           # Slide-to-dismiss HUD cards
│       └── res/                                # Obsidian-themed HUD layouts & vector icons
└── shared/
    └── src/main/java/com/ridelink/shared/
        └── RideLinkProtocol.kt                 # Shared Bluetooth packet definitions & JSON codec
```

---

## Build & Setup

### Prerequisites
- Android SDK (`compileSdk 34`, `minSdk 26`, Java 17)
- Two Android phones paired via Android Bluetooth settings

### Build & Install
```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Device Setup
1. Install the same APK on both phones and pair them in Android Bluetooth settings.
2. On the **pocket phone**, select **Companion** and grant Location, Bluetooth, Notification Access, Phone/Call permissions, and Accessibility access (for remote call/delivery button triggers).
3. On the **handlebar phone**, select **Main Display**, grant Bluetooth/Display permissions, and optionally download offline map tiles and BRouter `.rd5` regions in **Offline Maps** so it operates without mobile data.

---

## Activity Submission Summary

### 1. What Was Intended
Translate a practical riding problem—protecting a primary smartphone's camera from handlebar vibration, conserving its battery during long shifts, and avoiding unsafe pocket-phone handling—into an implemented, working two-phone system using an existing spare Android device instead of dedicated hardware or a second mobile plan.

### 2. What Was Implemented
- A complete multi-module Android application (`app` and `shared`) supporting both **Companion** and **Main Display** roles in one APK.
- Custom Bluetooth Classic SPP synchronization for GPS, routes, navigation instructions, call states/audio routes, and Swiggy Partner order stages.
- MapLibre 45° 3D navigation HUD with offline map tile and BRouter `.rd5` road-segment downloads.
- Glove-friendly call controls and Accessibility-backed delivery stage automation.

### 3. Who Was Involved & AI Tool Disclosure
- **Individual Contribution:** Solo project covering problem identification, system architecture, dual-phone workflow design, Android implementation, UI iteration, and device testing.
- **AI Assistance Disclosure:** An AI coding assistant was used during development to accelerate Kotlin/Android boilerplate, troubleshoot Android API compatibility edge cases (such as `CallStyle` notifications and MapLibre camera handling), and iterate on XML UI layouts. All product requirements, architectural direction, physical multi-device setup, and final verification decisions were made by the author.

### 4. Challenges Encountered
- **Android Call-Control Fragmentation & Android 14+ Background Restrictions:** Cellular calls and VoIP/CallStyle notifications (e.g., WhatsApp, Dialer) expose different control mechanisms, and Android 14+ restricts background `PendingIntent` launches. Solved in `CallController.kt` with a layered fallback chain (`PendingIntent` with `MODE_BACKGROUND_ACTIVITY_START_ALLOWED`, `TelecomManager`, `AudioManager`, and an Accessibility fallback) plus immediate active-call state syncing on Bluetooth reconnect.
- **Delivery Stage Detection & Stale Order Cards:** Delivery partner screens transition across multiple stages (`ACCEPT` → `REACHED_PICKUP` → `PICKED_UP` → `REACHED_CUSTOMER` → `DELIVERED`) with varying button labels, and finished orders could linger on the HUD. Solved by mapping stage-specific keyword sets (plus user-configurable accept keywords) in `SwiggyAccessibilityService.kt`, auto-clearing inactive orders, and adding slide-to-close dismissal (`SwipeDismissLayout.kt`).
- **Glove-Friendly HUD Ergonomics:** Early HUD layouts had redundant indicators and hard-to-reach controls. Multiple UI iterations reorganized zoom and call controls into thumb reach, standardized spacing tokens, and consolidated secondary settings into an inline glass panel.
- **Offline Operation on a Secondary Phone:** Built an in-app tile + BRouter `.rd5` downloader so the handlebar phone functions without a SIM card or constant internet connection.

### 5. Outcome, Evidence & Scope Notes
- **Tangible Deliverable:** Complete Android source repository (`submission` branch, built on 14 commits across `main` and `rider-full`) producing a working debug APK (`app-debug.apk`).
- **Distinguishing Facts from Assumptions / Limitations:**
  - *Verified in code & build:* Dual-role APK architecture, Bluetooth Classic SPP protocol, MapLibre 3D rendering, offline `.rd5`/tile downloader, multi-fallback call controls, and Swiggy Partner accessibility bridge.
  - *Operational scope & limitations:* Designed as a personal/prototype two-phone setup rather than a mass-market Play Store release. Delivery app automation relies on Android Accessibility UI text matching against `in.swiggy.deliveryapp`, so future updates to the target app's UI labels may require updating the keyword list or custom accept keywords in Settings. Primary-phone battery conservation and vibration isolation come from keeping the pocket phone's screen off and off the handlebar; exact battery savings vary by device, shift length, and screen brightness.

### 6. Individual Ownership
Conceived the two-phone architecture from practical two-wheeler riding constraints, built and refined the Android application and Bluetooth protocol end-to-end, and validated the workflow across physical Companion and Main Display devices.
