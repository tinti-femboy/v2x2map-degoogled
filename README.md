**V2X2MAP** is an open-source receiver and live map for **ITS-G5 / V2X** traffic — the 5.9 GHz IEEE 802.11p messages cars and roadside infrastructure send to coordinate.

Hardware: an ESP32-C5 dev board (about $20) connected to an Android phone.

![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-support-ff5e5b?logo=ko-fi&logoColor=white)](https://ko-fi.com/711it)
[![PayPal](https://img.shields.io/badge/PayPal-tip-00457C?logo=paypal&logoColor=white)](https://paypal.me/711IT)

<table>
<tr>
<td><img src="docs/screenshot_01_main.png"         alt="Live map"    width="160"/></td>
<td><img src="docs/screenshot_02_settings_top.png" alt="Settings 1"  width="160"/></td>
<td><img src="docs/screenshot_03_settings_mid.png" alt="Settings 2"  width="160"/></td>
<td><img src="docs/screenshot_04_settings_bot.png" alt="Settings 3"  width="160"/></td>
</tr>
</table>

## Acknowledgements

V2X2MAP is a fork of [**opentrafficmap/its-g5-receiver-firmware**](https://codeberg.org/opentrafficmap/its-g5-receiver-firmware) (Codeberg), adapted for the Waveshare ESP32-C5-WIFI6-KIT devboard, extended with BLE streaming, the Android app, and the Windows installer.

Built on open source: [MapLibre Native](https://maplibre.org/) (BSD 2-Clause) for the map, map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL) served as Protomaps-schema vector tiles, [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android) (MIT), Eclipse Paho MQTT (EPL 2.0), Android Material Components and FlexboxLayout (Apache 2.0). The full list is on the app's licences screen.

---

## Messages

Cars and roadside units (RSUs) broadcast standardised safety messages on the dedicated 5.9 GHz V2X band:

- **CAM** — Cooperative Awareness: position and speed
- **DENM** — Decentralised Environmental Notification: hazard warnings
- **SPATEM** — Signal Phase + Timing: traffic-light countdown
- **MAPEM** — intersection geometry

V2X2MAP captures these in promiscuous mode, decodes the GeoNetworking headers locally, and plots each message as a colour-coded marker on an OSM map. Everything runs on the phone, without a cloud round-trip.

---

## Hardware

One **Waveshare ESP32-C5-WIFI6-KIT** dev board and any Android phone with USB-OTG or Bluetooth LE.

The board supports 5.9 GHz IEEE 802.11p; the firmware drives it as a sniffer and forwards captured frames to your phone.

<img src="docs/hardware.jpg" alt="Waveshare ESP32-C5-WIFI6-KIT dev board" width="340"/>

The board is sold as the **Waveshare ESP32-C5-WIFI6-KIT** (the module is an ESP32-C5-WROOM-1), with a PCB antenna or an external antenna connector. Search for that name at Waveshare or any electronics retailer.

---

## Features

| Feature | Description |
|---|---|
| **Live map** | MapLibre Native vector map (OpenStreetMap data from basemap.netzkarte.app), styles picked from the server; no Google dependencies |
| **Dark map** | In dark mode (forced in settings, or following the system) the base map is darkened too, whatever style the server offers — see [Dark map](#dark-map) |
| **Grouped frame log** | One row per station (MAC); expandable to last 20 frames; shows type icon, speed, distance, 🔒/🔓 secured |
| **CAM markers** | One marker per vehicle, updated in-place with baked-in heading + speed label |
| **Compass mode** | Bearing-up FAB rotates the map to keep your heading at the top |
| **Own GPS track** | Optional blue polyline traces your route |
| **Auto-follow** | Map pans with you; zoom stays as set |
| **Cycling HUD** | Full-screen handlebar display: speed, next traffic light with countdown, speed advice, intersection drawing, ride analytics, V2X radar over a faint map; GPS gaps filled by the motion sensors, smooth enough for a fast car as well — see [Cycling HUD](#cycling-hud) |
| **Geiger-counter mode** | Audio + haptic tick on every frame, distinct beep + buzz on DENM hazard |
| **BLE + USB auto-reconnect** | Exponential-backoff reconnect on cable pull or BT drop — no user interaction |
| **Offline maps** | MapLibre offline regions + tile cache up to 600 MB |
| **PCAP recording** | One tap records to standard `.pcap`; open directly in Wireshark (link type 105 = IEEE 802.11) |
| **Multi-broker MQTT** | One input field per broker, add/remove with + / 🗑; per-type message filter |
| **i18n** | English default, German for German-locale devices — all UI, errors and notifications |

---

## Cycling HUD

A full-screen heads-up display for the handlebar mount. Open it with the speedometer button above the compass button; long-press that button for the **demo ride** (no hardware needed). Close it with the ✕ or the back button.

It needs GPS (the usual location permission) and a receiver that has heard the intersection's **MAPEM** (geometry) and **SPATEM** (signal timing). The geometry of every signalised intersection it has seen is kept in the app's private storage, so it is already known the next time you pass.

**How the advice is made.** Your GPS track is matched to the ingress lanes of nearby intersections (bike lanes preferred, switchable). The lane's connections name the signal groups that apply to you, the SPATEM time marks become a forecast of the next phases, and from distance, speed and forecast the HUD works out the speeds at which you cross the stop line inside a green window — with a margin at the start and at the end of the green, so the advice survives a late reaction. The result is one of *hold*, *speed up*, *ease off*, *stop*, *wait*, *go* or *clear* (amber too close to stop for). A band is only ever recommended for greens the roadside unit has actually announced; when none can be reached the HUD says *stop* and estimates how long you will stand.

| Page | What it shows |
|---|---|
| **Ride** | next-light card (colour, seconds left, advice) · phase ribbon with your ETA, the arrival window that catches green and a strip of all signal groups of the junction · speed gauge with the recommended band, the speed limit and the RSU's advisory speed on the rim · heading-up drawing of the intersection with lanes, live signal states, your track, other road users (CAM) and hazards (DENM) |
| **Analysis** | distance, time, average / max speed, stops, share of lights crossed on green, red-light waiting, climb · speed history with acceleration strip, stops and crossings · time–space diagram of the approaching light with your projected arrival · ledger of the stop lines you crossed |
| **V2X** | message-rate chart per message type · stations, RSUs, intersections, signed share · radar of stations and hazards around you, with a faint map behind it and the heading the app believes you face (`HDG 237° SW`, a red N on the rim) · active DENM alerts |

Swipe sideways (or tap the dots) to change pages, tap the ✕ to leave, long-press for the HUD settings. Themes: auto (dark whenever the app is in dark mode, otherwise the ambient-light sensor decides), dark, AMOLED black, light, high contrast.

**GPS between the fixes.** A phone delivers one GPS fix a second. While the live HUD is open, the accelerometer, gyroscope and rotation-vector sensor fill the gaps: the horizontal acceleration is rotated into east/north (so it works however the phone is mounted), projected on your direction of travel and integrated to speed and distance, and the yaw rate turns the heading through bends. Each fix re-anchors position, Doppler speed and course (the sensor samples since the fix's true measurement time are re-integrated, so latency does not matter), the accelerometer bias is learned while GPS says you ride steadily, and a trust factor compares what the sensors predicted with what GPS measured. A phone that sways in a bag or a wrongly oriented sensor lowers the trust until the HUD is back on plain GPS — the status bar shows **GPS+IMU** while the sensors are in use. In a simulated stop-and-go ride the speed error between fixes drops from about 0.7 to 0.1 m/s. Switch it off under *GPS & sensors*.

**In a car (as a passenger).** The same fusion keeps the speedometer counting up smoothly under hard acceleration, e.g. a fast electric car launching at 8 m/s². Three things make that work: the clamps that used to cap the integrated acceleration and the allowed drift from GPS are far looser (15 m/s² and 20 m/s); the raw accelerometer is preferred over the vendor's gravity-filtered one, whose high-pass filter eats sustained acceleration; and the app learns the angle between the sensor frame and your direction of travel from GPS itself, so a compass that is off in a car (steel, speakers, magnets) no longer misdirects the acceleration. The gauge also extrapolates from the last data to the instant of each screen frame, so the number moves at the display's refresh rate instead of in 10 Hz steps. In a simulated launch the worst 100 ms step is 0.14 m/s instead of 7.4 m/s with plain GPS, and the worst speed error 0.3 m/s instead of 9.7 m/s. Hold the phone steady: a phone that swings loosely switches the sensors off by itself.

**Map behind the radar.** On the V2X page a faint MapLibre map shows through the radar disc, turned like the radar so that "up" is the direction the app believes you are facing, centred on you and scaled to the radar range. If the map's N marker and the road layout disagree with reality, the heading estimate is off. The map is shown only on the live HUD, not in the demo ride or in mirror mode; the "© OpenStreetMap" credit appears under the radar. Switch it off or change its visibility under *Panels*.

<details>
<summary>HUD settings (Settings → Cycling HUD)</summary>

- **Display:** speed unit (km/h, mph, m/s), gauge maximum, theme, mirror image (for a windscreen reflection), keep screen on, maximum brightness, history length
- **Panels:** intersection drawing, heading-up / north-up, phase ribbon, other road users, map behind the radar and its visibility (10–70 %)
- **GPS & sensors:** fill GPS gaps with the motion sensors
- **Intersections & signals:** look-ahead distance, prefer bike lanes, discard signal data older than
- **Speed advice:** on/off, lowest and highest speed worth riding, margin after green starts / before it ends, comfortable braking, reaction time
- **Alerts:** hazard radius, vibration, tones, spoken cues; a button that plays the cues once
- **Demo & data:** start the demo ride, forget learned intersections, reset the HUD settings

</details>

**Limits worth knowing.** Phone GPS is good to a few metres, so the stop line distance is too; the advice is a recommendation, not a guarantee — keep your eyes on the road and obey the real signal. SPATEM time marks are only as good as the roadside unit's clock; the HUD uses the RSU's own timestamp when it sends one. Everything runs on the phone.

---

## Architecture

```
+---------------+     5.9 GHz 802.11p      +------------+
|  Vehicles &   |   CAM / DENM / SPATEM    |  ESP32-C5  |
|  RSUs         |  ----------------------> |  sniffer   |
+---------------+                          +-----+------+
                                                 |
                                  USB-Serial-JTAG | BLE-GATT
                                                 v
                                        +--------+--------+
                                        | Android app /   |
                                        | Python bridge   |
                                        +--------+--------+
                                                 |
                                                 | optional
                                                 v
                                          MQTT (cits1.opentrafficmap.org
                                                 or your own)
```

---

## Install

### Windows installer

1. Download **ITS-G5 Receiver Setup** from the [Releases page](../../releases/latest)
2. Connect the ESP32-C5 via USB
3. Run the EXE and follow three steps:

<table>
<tr>
<td align="center"><strong>Step 1 — Select COM port</strong></td>
<td align="center"><strong>Step 2 — Flash firmware</strong></td>
<td align="center"><strong>Step 3 — Set Node-ID</strong></td>
</tr>
<tr>
<td><img src="docs/installer-1-port.png"   alt="Installer step 1: select COM port"   width="260"/></td>
<td><img src="docs/installer-2-flash.jpg"  alt="Installer step 2: flash firmware"    width="260"/></td>
<td><img src="docs/installer-3-nodeid.png" alt="Installer step 3: set Node-ID"       width="260"/></td>
</tr>
<tr>
<td>The installer detects the board automatically. Pick the right port and click <em>Weiter</em>.</td>
<td>The installer writes bootloader, partition table and application to the C5. Takes 30–60 seconds.</td>
<td>The installer reads the MAC from the chip and pre-fills the Node-ID. Hit <em>Fertig – Bridge starten</em>.</td>
</tr>
</table>

---

### Manual build from source

<details>
<summary>Firmware (ESP-IDF)</summary>

```powershell
# once per shell — activate ESP-IDF toolchain
. .\esp-idf\export.ps1

cd V2X2MAP\firmware
idf.py build
idf.py -p COMx -b 921600 flash
```

</details>

<details>
<summary>Android app</summary>

```powershell
cd V2X2MAP\android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

On Linux or macOS use `./gradlew assembleDebug`; `./gradlew assembleRelease` builds the release APK (signed with the debug key unless you configure your own keystore). Or open `V2X2MAP/android/` in Android Studio. Min SDK 24 (Android 7.0), target SDK 34.

The app has no Google runtime dependencies: no Play Services, no Firebase, no Google Maps, and location comes from Android's own `LocationManager`. The *build* still downloads the Android Gradle plugin and AndroidX from Google's Maven repository, plus Maven Central and JitPack (for usb-serial-for-android), so those hosts must be reachable.

</details>

<details>
<summary>Python bridge + dashboard</summary>

```powershell
cd V2X2MAP\bridge
python its_g5_bridge.py --port COMx --node-id <mac-without-colons>
```

Dashboard at `http://127.0.0.1:8080`. Default MQTT broker: `mqtts://cits1.opentrafficmap.org:8883`.

</details>

### Dark map

Android's dark mode only restyles the app's own views; the map is drawn from a style document that has no notion of it. So in a dark UI the app fetches the selected style, recolours it and loads the result (`DarkStyle.kt`):

- colours are remapped by what they paint, not simply inverted: land, water, parks and buildings become dark surfaces; roads and rails stay *lighter* than the land they cross; labels and icons become light with dark halos,
- plain colours, expressions (`interpolate`, `step`, `match`, `case`, `coalesce`, `rgb[a]`, …) and legacy zoom functions are handled; raster layers are dimmed; styles that are dark already are left alone,
- the original style is cached for offline use, and any failure (offline without a cached copy, an unreadable style) falls back to the original light style,
- **Settings → Dark map in dark mode** switches it off if you prefer a light map in a dark UI.

<details>
<summary>Tests and the HUD preview tool</summary>

```bash
# decoders (checked against ASN.1 reference vectors), signal forecast, speed advice, simulated rides
cd android && ./gradlew :app:testDebugUnitTest

# render the HUD pages to PNG on a plain JVM — no phone or emulator needed
gradle -p tools/hud-preview run --args="/tmp/hud-shots"                    # all scenarios
gradle -p tools/hud-preview run --args="/tmp/hud-shots slow light de"      # one scenario, light theme, German
```

`tools/cits-vectors/gen_vectors.py` regenerates the SPATEM/MAPEM test vectors and the demo-ride assets with an independent ASN.1 implementation (instructions in its header).

</details>

---

## Support

V2X2MAP is open-source and free. Tips:

- **Ko-fi:** https://ko-fi.com/711it
- **PayPal:** https://paypal.me/711IT

---

## Legal

Receiving and forwarding ITS-G5 radio data may be subject to national telecommunications law and data-protection law. The Android app shows a disclaimer on first launch. Use at your own risk.

Code is published under the **MIT License** — see [`LICENSE`](LICENSE).
