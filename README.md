# RideLink

Single unified Android app turning a spare Android phone into a handlebar navigation and Bluetooth call display connected to your pocket phone.

## Roles (Selected on First Launch)
- **Companion (Pocket Phone)**:
  - High-accuracy Fused Location (`Priority.PRIORITY_HIGH_ACCURACY`, 800 ms) streamed over Bluetooth Classic SPP.
  - Parses shared Google Maps single-stop and multi-stop links (`/maps/dir/...`, `geo:`, `maps.app.goo.gl`) and routes via OSRM or offline BRouter `.rd5` segments.
  - `NotificationListenerService` forwarding turn-by-turn updates and incoming call controls (answer / decline / mute / speaker / optional auto-answer) without disturbing Bluetooth headset audio.
- **Main Display (Handlebar Unit)**:
  - MapLibre OpenGL 45° 3D tilted Satellite & Street navigation view with travel-direction heading lock, free pan/rotate/tilt + `RE-CTR`, dynamic speed/turn zoom, live `km/h` badge, and sharp anchored bottom dock.
  - Glove-friendly incoming call and active call controls.
- **In-App Offline Maps & Routing Downloader**:
  - Pick any location by search, current GPS, or tapping on the interactive map + radius (`5–80 km`), OR multi-select Indian States & UTs.
  - Previews estimated download size and caches both MapLibre map tiles and matching BRouter `.rd5` offline road routing segments.

## Build & Install
```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
Install the same APK on both phones, pair them in Android Bluetooth settings, and select **Companion** on your pocket phone and **Main Display** on your handlebar phone.
