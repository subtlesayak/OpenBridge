# Current release provenance

The bundled Android runtime inventory resolves 83 coordinates. Media3 1.11.1
supplies original-video playback, editing and export. Nordic Android BLE Library
2.11.0 supplies the DJI control connection. GShockAPI 1.8.5 supplies the Casio
watch input. Guava 33.7.2-android is selected by a runtime version constraint.
The app credits these libraries, the research references, and the media
verification tools in Settings → About OpenGrip.

The inventory records licenses for all 83 resolved coordinates, including
metadata entries. License assignments were checked against the resolved POMs,
their parent POMs where applicable, and the pinned upstream license records.
All distinct license texts found in the runtime AARs and JARs are represented
in the APK's bundled notices or license entries. The Roboto Medium font and ZXing
scanner sound were byte-matched to their dependency artifacts. The separate
Kotlin/JVM notices retain attribution for incorporated upstream code.

The previous inventory flagged eight icon origins. Build 129 uses locally
drawn paths for `ic_bridge`, `ic_control`, `ic_gallery`, `ic_remote` and
`ic_settings`. `ic_arrow_back`, `ic_arrow_forward` and `ic_close` use the
credited Google Material Icons SVG artwork, adapted to Android VectorDrawable.
The historical icon findings below apply to their original checkpoints.

Android SDK 37.2, Android Gradle Plugin 9.4.0, Gradle 9.6.0 and JDK 21 build
the current app. The checksums in `gradle/verification-metadata.xml` cover
resolved build, app and test artifacts. Current notices are in
`THIRD_PARTY_NOTICES.md`. The version-specific records below retain earlier
packaging and research details.

---

# Code63 new asset and protocol diagnostic inventory

The toolbar refresh vector `app/src/main/res/drawable/ic_refresh.xml` was authored
locally from primitive paths for this change, with no imported artwork. SHA256
`9de633472b21901bf56958932f41742c5c65ccf9044a05159d1ff4929f8dbf8f`. Existing uncertain icon histories remain unresolved below.

Media-list pagination/counter/SD-retry work uses the retained public Osmosis
reference and existing captured fixtures. A debug-only, explicitly armed one-refresh
capture records only already validated00/26/00/27 media-list messages. Raw unknown
metadata can include camera filenames and other camera metadata. It is bounded to
2MB per capture, at most two app-private/no-backup files, excluded from exports and
uploads. Credential commands and photo/video download bodies are not recorded.
Private captures are not fixtures or assets and must not enter shipped/public files.
Prior Imaging Edge/Mimo research history remains intact; no formal clean-room or
legal-clearance claim is made.

---

# Code61 notice delivery update

The Code60 audit below remains version-specific. Code61 packages the public
notice/license texts, this provenance inventory and the resolved-library list,
with an offline About entry. Per-version transitive notice reconciliation, icon
origins and full research-influence mapping remain open. This does not establish
formal clean-room separation or legal clearance.

---

# Implementation provenance inventory — Code60 / 2026-11-10

This inventory precedes the new brand-neutral UI/capability work. It records origin,
known license evidence, research exposure and unresolved items. It does not establish
formal clean-room separation or legal clearance. Preserve the existing research
history rather than erase it during refactoring.

## Inventory

| Material | Origin and evidence | License/notice state | Modification or unresolved boundary |
| --- | --- | --- | --- |
| App Kotlin/native UI | Local project source; prior public docs, open-source research, device captures and official-app static research | Project-wide authorship/licensing statement needs deliberate owner decision; no root project license found | Original source and mixed research influences must be assessed component by component |
| Material 1.14.0 | Unmodified Gradle library | Apache2.0 text retained; upstream project license referenced in THIRD_PARTY_NOTICES | No claim that all transitives were individually checked |
| RecyclerView1.3.2 / ExifInterface1.4.2 | Unmodified AndroidX dependencies | AndroidX Apache2.0 origin documented; exact transitive notices still being reconciled | Listed in resolved inventory |
| ZXing Android Embedded4.3.0 / Core3.5.3 | Unmodified JourneyApps/ZXing dependencies; local QR decoding | Apache2.0 retained | Dependency supplies only raw APK asset `zxing_beep.ogg` |
| Resolved app libraries | 59 non-provided entries from Code60 lint artifact model | Versioned CSV/JSON inventory; only one embedded license file found in inspected class archives | Exact per-version transitive license/NOTICE verification remains open; no private cache paths included |
| Gradle wrapper 9.6.0 / AGP 9.4.0 / JDK | Build tooling, separate from shipped app runtime | Existing build notices retained; Gradle Apache2.0 | Do not mistake all build tooling for bundled APK components |
| DJI frame vectors | Ten literal vectors from official demo revision92fe23e5a749f189593f980a26a105c3bb66aa1c | Complete DJI_SOURCE_LICENSE retained, including MIT grant and EULA references | Test-only; not general permission for all DJI material |
| Osmosis manifest fixtures | Three binary fixtures byte-match pinned207c5ca61a7d9f00fa2b625cceec38c77f769d61 | MIT2026 Konrad Iturbe, sibling LICENSE retained | Copied test data, absent app APK |
| Osmosis protocol reference | DumlFrame, GalleryBleHandshake and media-session research | Pinned MIT reference notice retained | Runtime source correspondence not conclusively audited; do not claim all protocol logic independent |
| Sony Imaging Edge7.8.6 research | SonyWifiQr W01 behavior; retained PTP initialization notes | Proprietary official application; no source/artwork reuse license inferred | Research influence established; full component mapping remains open |
| DJI Mimo2.12.4 native research | DumlZoomSession generic02/34 and02/81 readback details | Proprietary official application; no source/artwork reuse license inferred | Shipped guarded experiment influenced by research; not physically validated Action6 zoom |
| Existing eight vector icons | Local resource tree, simple paths | Individual creation/source history not recorded in available notices | Resolve history or replace uncertain icons; absence of official art in bounded APK scan is not origin proof |
| Code60 Select/Share vectors | Created locally during this implementation using primitive paths in existing24dp/1.7stroke system | Creation scripts/hashes retained locally | No imported official-app artwork |
| Fonts | Android platform sans fonts | No bundled custom font found | Platform availability, not a copied font distribution |
| UI copy/composition | Native Material controls; screenshot-informed usability requirements | No official screenshots/artwork bundled in inspected APK | Avoid distinctive copied wording/layouts; further correspondence audit remains open |

## Bounded packaging inspection

Inspected debug APK SHA256 `74478267f469fd0dc494802a8b411ec8ee07149cdd0e1de5ef469a22614afaea`:
991 ZIP entries,13 DEX files and8331 defined classes. No assets directory, native
libraries, custom fonts, photographs, official-app package classes, test vectors,
manifest fixtures or checked private Windows-path/name/research markers were found.
Only raw resource: dependency ZXing beep. Only explicit license entry:
`META-INF/androidx/constraintlayout/constraintlayout-core/LICENSE.txt`.

This bounded check does not prove absence of copied snippets. Dependency packaging
commonly omits aggregate license resources; the inventory does not infer compliance
or infringement from that fact alone. Package a deliberate notice/license set next.
Private captures, official binaries, credentials, identifiers and user media stay
outside shipped artifacts and public deliverables.

## Prioritized follow-up

1. Package aggregate notices/licenses and expose them in About/support.
2. Reconcile59 resolved artifacts with per-version source metadata and NOTICE files.
3. Resolve or replace the eight icons with uncertain creation history.
4. Map official-app research influence for Sony HTTP/PTP and experimental DUML code.
5. Apply brand-neutral headings with explicit adapter compatibility context, then
   introduce supported/unsupported/unknown per-feature capability decisions.

Strict clean-room work, if required later, needs a behavior-only specification and
an independent implementer not exposed to proprietary implementation details. No
such separation is asserted for the current source.
