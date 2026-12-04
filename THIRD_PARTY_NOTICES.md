# Third-party notices

OpenBridge combines locally developed Kotlin code with the third-party dependencies
listed below. Protocol behavior and usability requirements were informed by public
documentation, open-source references, device captures, and documented static
analysis of Sony Imaging Edge and DJI Mimo. Copied test fixtures are identified
separately. Formal clean-room separation has not been established.

See `docs/IMPLEMENTATION_PROVENANCE.md` and the current Android runtime inventory
in `app/src/main/assets/notices/RESOLVED_LIBRARIES.csv`. The app shows both under
Settings → About OpenBridge → Dependencies and licenses.
The previous blanket independent-implementation statement was too broad. The
PANDAJSR/OSMO-Remote repository was inspected without a root license; no reuse
permission is inferred from its availability. Component correspondence remains
part of the provenance audit.

`app/src/test/resources/dji_connection_vectors.txt` contains ten numeric frame
vectors from DJI's Osmo-GPS-Controller-Demo revision
`92fe23e5a749f189593f980a26a105c3bb66aa1c`, path
`test/connect_cmd_frame_builder/connect_cmd_frame.txt`. The complete upstream
license is retained in `docs/DJI_SOURCE_LICENSE.txt`, including DJI's MIT demo
grant, EULA references and notices. Copyright (c) 2025 SZ DJI Technology Co., Ltd.

The app compiles against Android SDK 37.2, targets API 37 and supports API 31
and later. It uses Android Gradle Plugin 9.4.0 with built-in Kotlin support,
Gradle 9.6.0 and JDK 21. JUnit 4.13.2 and OkHttp MockWebServer 4.12.0 support
the test suites. Gradle is distributed under Apache License 2.0.

Independent project; Sony, DJI and their product names belong to their respective
owners. No affiliation or endorsement is claimed.

## DJI microphone USB protocol reference

The DJI microphone USB status and setting commands use dji-mic-mo by
usokawa_ as a protocol reference. Source is available at
https://github.com/usokawa/dji-mic-mo. The BSD-2-Clause notice is bundled
as `DJI_MIC_MO_LICENSE.txt`.

## DJI-Remote reference

rhoenschrat/DJI-Remote revision 8b264c29751817a1e04f91950714f29fc3566575
informed the experimental DJI wake timing and scan order. The ESP32
firmware served as a behavioral reference. Source and MIT license:
https://github.com/rhoenschrat/DJI-Remote/tree/8b264c29751817a1e04f91950714f29fc3566575

## Gadgetbridge button events

OpenBridge uses the documented Huami button events from the separately
installed Gadgetbridge app. Gadgetbridge provides watch pairing and
reports supported gestures through its Device actions broadcast option.
https://gadgetbridge.org/internals/automations/intents-gadget/#huami-gadgets-with-a-button

## Gallery protocol references

DUML wire-format research and the public session test vector reference Osmosis
revision 207c5ca61a7d9f00fa2b625cceec38c77f769d61 (MIT, copyright 2026
Konrad Iturbe), which credits dimadesu/dji-remote for BLE framing research.
The reference license is retained in docs/OSMOSIS_REFERENCE_LICENSE.txt.
Copied test fixtures are identified separately. Runtime source correspondence
remains under review; no broader independent-authorship assertion is made.


## Material Components for Android 1.14.0

Used as an unmodified Gradle dependency for native Material 3 Expressive views.
Copyright The Android Open Source Project, Apache License 2.0. AndroidX transitive
dependencies retain their upstream licenses. Source/license:
https://github.com/material-components/material-components-android/blob/1.14.0/LICENSE
https://www.apache.org/licenses/LICENSE-2.0

## Nordic Android BLE Library 2.11.0

The DJI control client uses this unmodified Gradle dependency for its GATT
connection and request queue. Copyright (c) 2015 Nordic Semiconductor.
The BSD 3-Clause license is bundled as NORDIC_BLE_LICENSE.txt.
https://github.com/nordicsemi/Android-BLE-Library/blob/2.11.0/LICENSE

## GShockAPI 1.8.5

OpenBridge uses the unmodified AAR to read button information from an explicitly
selected, Android-bonded Casio watch. Copyright (c) 2023 Ivo Zivkov, MIT License,
bundled as GSHOCK_API_LICENSE.txt. Smart Sync served as a hardware reference.
Its source and APK are not packaged in OpenBridge. Timber 5.0.1 (Jake Wharton)
and Gson 2.13.2 (Google) are Apache License 2.0 runtime dependencies.
https://github.com/JakeWharton/timber
https://github.com/google/gson
https://github.com/izivkov/GShockAPI/tree/1.8.5

## OkHttp 4.12.0 and Okio 3.6.0

OkHttp provides the WebSocket connection to OBS Studio. Okio provides
OkHttp’s I/O. Both are from Square and use Apache License 2.0.
https://github.com/square/okhttp
https://github.com/square/okio

## AndroidX Media3 1.11.1

Used for verified-original playback, trim thumbnails, crop and colour effects,
and AVC or HEVC MP4 export. The editor supports applying a selected .cube LUT
for D-Log M to Rec.709 conversion.
Copyright The Android Open Source Project, Apache License 2.0.
Media3's Sonic audio processor is based on the Sonic library, copyright (c)
2010 Bill Cox. Both use Apache License 2.0.
https://github.com/androidx/media/tree/1.11.1
https://github.com/waywardgeek/sonic

## Bundled artwork and audio

- OpenBridge’s built-in confirmation chime is a project-generated WAV.
- Roboto Medium 2.137, copyright 2011 Google Inc., is packaged as
  `roboto_medium_numbers.ttf` by Media3 UI 1.11.1. Apache License 2.0.
  https://github.com/googlefonts/roboto-2/blob/main/LICENSE
- Google Material Icons supplies the back, forward and close artwork.
  The SVG paths are adapted to Android VectorDrawable with theme colour and
  directional mirroring for the arrows. Apache License 2.0.
  https://github.com/google/material-design-icons/blob/master/LICENSE
- ZXing Android Embedded supplies `zxing_beep.ogg`, the scanner confirmation
  sound. Apache License 2.0.
  https://github.com/journeyapps/zxing-android-embedded/blob/master/COPYING

## Guava 33.7.2-android

Guava supplies runtime utilities used by Media3. The Gradle version constraint
selects the release that fixes CVE-2026-102554. Guava is distributed under
Apache License 2.0.
https://github.com/google/guava/security/advisories/GHSA-xxph-c9ww-hj94

## Kotlin runtime

Kotlin standard library 2.2.10 and Kotlin Coroutines 1.10.2 supply language
runtime support and asynchronous work. Both use Apache License 2.0.
The offline Kotlin standard library notices credit the Guava Authors,
Google Web Toolkit, ThreeTen Backport, and Boost contributors for code
incorporated into the Kotlin/JVM standard library. The full BSD and Boost
license texts are in `KOTLIN_THIRD_PARTY_NOTICES.txt`.
https://github.com/JetBrains/kotlin
https://github.com/Kotlin/kotlinx.coroutines

## QR scanner

ZXing Android Embedded 4.3.0 (JourneyApps/ZXing authors) and ZXing Core 3.5.3
are unmodified Apache License 2.0 Gradle dependencies. QR decoding runs locally.
Sources/licenses: https://github.com/journeyapps/zxing-android-embedded
and https://github.com/zxing/zxing. The shared Apache License 2.0 text is
bundled as APACHE_2_0.txt.

## AndroidX ExifInterface 1.4.2

Used as an unmodified Apache License 2.0 Gradle dependency to retain supported
camera EXIF when creating reduced JPEGs. Copyright The Android Open Source Project.
Source/license: https://android.googlesource.com/platform/frameworks/support/+/androidx-main/exifinterface/
https://www.apache.org/licenses/LICENSE-2.0


## Additional copied protocol fixtures (tests only)

`app/src/test/resources/gallery-fixtures/nano_45.bin`, `oa6_internal_2.bin` and
`oa6_sd_3.bin` are copied from the pinned Osmosis manifest fixtures and byte-match
that revision. MIT copyright 2026 Konrad Iturbe; the sibling fixture LICENSE.txt
and `docs/OSMOSIS_REFERENCE_LICENSE.txt` retain the upstream grant. These fixtures
are not in the app APK. Do not describe these literal fixtures as independently authored.

## Runtime inventory and bundled notices

The inventory lists 89 coordinates from the debug and release runtime graphs.
Each entry identifies its declared license and scope. The list includes bills
of materials, variant selectors and Guava's empty ListenableFuture
compatibility artifact.

Settings → About OpenBridge links to the upstream projects. Dependencies and
licenses includes the full inventory, provenance and license texts. Apache-2.0
entries share the bundled Apache License 2.0 text. The Nordic BLE BSD-3-Clause
and GShockAPI MIT texts are bundled separately.

## Media research and verification tools

FFmpeg and FFprobe independently verify exported video, audio, and colour
metadata, including the private export-resume tests. The libplacebo project
informed the floating-point LUT sampling work. ExifTool and telemetry-parser
informed research into DJI camera metadata. These tools and references are
outside the Android app's runtime inventory.

https://github.com/FFmpeg/FFmpeg
https://github.com/haasn/libplacebo
https://github.com/exiftool/exiftool
https://github.com/AdrianEddy/telemetry-parser

## Sony protocol research

Camera GPS Link provided a reference for Sony RMT-VP2 Bluetooth command
handling during Sony remote reconnect research.
https://github.com/ekutner/camera-gps-link

## Official-application research influence

- `SonyWifiQr` was informed by Imaging Edge W01 QR parser behavior. Related Sony
  PTP initialization research is retained for component-level correspondence review.
- `DumlZoomSession` records DJI Mimo native generic 02/34 command and 02/81 readback
  research. Experimental guards and unverified Action6 status remain explicit.
- Imaging Edge screenshots informed usability requirements. This does not supply
  an official source/artwork license or establish formal clean-room separation.

No legal-clearance or infringement-free claim follows from this inventory.
