# Universal device interoperability refactor

## Repository audit

| Area | Current implementation | Migration seam |
| --- | --- | --- |
| Navigation and onboarding | `MainActivity` owns Devices, Assignments, Routines and Settings. Devices has separate input and output discovery views. Ride sessions open from Settings or their notification. `OnboardingActivity` has discovery and a guided Sony grip plus DJI camera setup. | Generate the remaining Devices and Assignments lists from the registry and adapter capabilities and open contextual setup from each adapter. |
| Sony grip | `SonyPeripheral` is an Android GATT server and advertiser. It owns pairing and write admission. `SonyCommandDecoder` interprets FF01 writes. The transition fence and `BridgeCoordinator` handle press eligibility, pairing suppression, test mode, profile, bank, and routine precedence. | Translate an eligible control activation after these gates. Keep protocol and pairing code in the adapter. |
| DJI cameras | `camera-dji-ble` manages BLE, identity, authorization and writes. `camera-core` owns protocol framing, model support, session state and command results. `BridgeService` resolves active or pinned links, prevents stale input and coordinates camera ownership. | Expose compatible actions through an output endpoint. Preserve link-revision checks and remote write cancellation. |
| Other input adapters | Casio has a separate watch transport and gesture state machine backed by GShockAPI. Gamepads and other Android HID controls use Android input events. Gadgetbridge has a separate software input entry point. | Keep the per-adapter tests and normalize observed controls before mapping. Document delivery when OpenBridge is foreground, background and locked for each adapter. |
| Other output adapters | Media sessions, Android phone actions, Bluetooth HID computer controls, Sony Wi-Fi, Insta360 Wi-Fi, DJI USB Mic and OBS are dispatched through separate service paths. | Advertise actions and permission requirements from endpoints. Keep reconnect and command results tied to the selected device. |
| Routines | `TakeMacroRunner` handles ordered steps, result handling, deadlines and cancellation. `BridgeService` builds device-specific steps and owns timer and alarm coordination. | Route steps through the same output contracts while retaining existing timeouts, wake-lock handling and failure policy. |
| Gallery and rides | The supported gallery entry point hands the camera to Cameraderie. Legacy media, editor and queue classes remain in the app tree alongside Media3 dependencies, camera ownership guards and the legacy transfer exporter. Ride sessions have separate capture and export. | Trace reachability and dependencies before removal. Preserve transfer read access, connection ownership, rides and all user data. |

### Persistence and upgrade compatibility

- Named profile IDs and the active selection live in `remote_profiles`. The default uses `mappings`, and named profiles use `remote_profile_<id>`. Existing controls, target pins, routine references and settings use adapter-specific preference keys and enum strings.
- Portable profile formats range from `opengrip-profile-1` through `opengrip-profile-21`. Some exported references require the user to reassign a local device. Device registration and assignment conversion must preserve those semantics.
- DJI bookmarks and authorization live in `dji`; the primary bookmark and additional saved camera records use different keys. Bluetooth bonds are Android state. OpenBridge also maintains separate interface, output-device and Gadgetbridge preferences.
- The app uses package `app.gripbridge` and version code 130 at this checkpoint. Shared camera Gradle modules may be sourced from a different checkout. An in-place upgrade needs the existing signing identity.
- Introduce a versioned registry alongside legacy storage. Migrate each existing default, explicit assignment and device reference idempotently. Verify interrupted migration and upgrade with multiple named profiles, pins and unavailable devices before retiring legacy reads.

### Hardware evidence

Previous builds verified GP‑VPT3 recording on an Action 6 after pairing, Casio photo and video controls, Casio locked-screen X4 mode changes, DualSense X4 and DJI capture, Sony Wi-Fi capture on an a7 III, Galaxy playback through headphones and Mac HID media controls. The Sony grip has also shown repeat pairing or missing presses in reconnect tests. DJI sleep was observed on hardware; experimental wake did not confirm that the camera woke. The test matrix distinguishes hardware results from synthetic fixtures. [Release verification](../CHANGELOG.md)

## First routing slices

The existing direct Sony Camera profile resolves a grip mapping and chooses the primary or pinned DJI link. An accepted activation enters `DjiAssignmentRouting`, which projects the legacy mapping into a trigger and action for `AssignmentEngine`. The output adapter calls the existing DJI session and forwards its receipt to the app's existing action feedback. Transmission or entry into an adapter does not imply acknowledgment. The engine can also identify a matched route in preview without executing it. The existing Test a button path still takes its earlier preview exit.

Banked grip controls that use the same direct camera dispatcher and Casio direct DJI camera assignments enter the same engine. Casio retains its gesture eligibility checks, shutter guard and feedback revision checks. Combined camera actions and remaining output types still use their legacy dispatchers.

## Device registration

The bridge reconciles the trusted Sony peer, selected Casio watch, and saved authorized DJI bookmarks into a common registry. It records a random device ID per adapter-local reference in the private `interop_devices_v1` preferences. The lookup keys are digests of namespaced references and the descriptors contain no raw Bluetooth addresses. Displays and normalized routing can reuse the same IDs across restarts and changes to a camera's display name. The existing pairing and bookmark stores still control connection authorization. Device reconciliation makes no Bluetooth requests and does not modify those stores.

The Devices screen uses registrations when deciding whether to show existing Sony, Casio, and DJI cards. Existing setup and live connection states can still show the relevant card. Capabilities describe the currently implemented controls and actions, with connection and camera-mode checks still handled by their adapters. The watch registration describes the selected watch slot; gesture availability varies by model. An active link without a saved registration still uses the appropriate legacy fallback ID.

The current projection follows legacy selection and removal. Choosing a different Casio removes the prior selection from the registry. Explicit forget removes the corresponding ID when it is no longer in the source, so registering the same reference later creates a new ID. A failed preference write keeps the same ID in memory and retries. Versioned profile and assignment migration remains separate.

## Discovery and HID setup

The Add devices button keeps Inputs and Outputs separate. Both use one discovery view with live rows and connection guides. The Android discovery adapter supplies connected HID controls, bonded supported watches and computers, installed Gadgetbridge, currently linked cameras, and recognized USB receivers. A passive discovery refresh makes no connection or authorization requests. Connecting a new camera still uses its existing BLE scan, QR or Wi-Fi guide.

Selecting an Android HID device saves its reported controls in private, versioned preferences. Its saved Devices entry opens a capability-driven control list and the existing action editor. Test controls opens the shared input identification mode, which pauses mappings. Android HID delivery still depends on window focus. The saved input page edits device-specific assignments in the selected profile. A missing override inherits the complete shared controller mapping. Explicit Unassigned suppresses it. Local profile copies carry the overrides, while portable exports omit settings tied to local device IDs.

Input identification carries the registered device ID into the action picker and intercepts the press before execution. The Sony grip, Casio and controller direct DJI actions now share the normalized dispatch path and the existing adapter safeguards. Android can report the same persistent descriptor for multiple connected inputs. OpenBridge refuses to register a shared descriptor while both are present and suspends saved mapping dispatch if a collision appears. It does not infer separate identities if one indistinguishable device is swapped for another. [Android InputDevice descriptor](https://developer.android.com/reference/android/view/InputDevice#getDescriptor())

## Routine assignments and Gadgetbridge

An enabled Gadgetbridge integration has a registry entry with one watch control and four gestures. The existing receiver still requires the sender's signature permission and applies its duplicate-press interval before accepting an event. The normalized event carries the registry ID, the gesture and the original receive time. Listening in Test controls or assignment learning exits before dispatch.

Gadgetbridge, the Sony grip, Casio, and controller or phone buttons project saved routine bindings into the shared assignment engine. The routed action asks the existing routine runner to start. A successful launch is distinct from each step's transmission or confirmation. The current runner still owns action order, conditions, timing, retries where supported, and cancellation. Scheduled, ride and on-screen routine entry points still use the same runner.

## Phone and computer media

The built-in phone media endpoint and computers selected in saved profiles have registry identities and separate sets of supported actions. A phone-only action such as Like track cannot dispatch to Bluetooth HID. Computer identities are reconciled across profiles, so switching profiles can select another computer without removing a saved one.

Grip, watch, controller and phone button playback mappings use the shared router. Manual media controls, Combined media actions and playback steps in routines use it as well. The Android media adapter still selects the player and the Bluetooth HID adapter still owns the selected host connection. The router forwards the adapter's original delivery receipt and keeps the existing routine connection fences. It does not treat a sent Android or HID request as verified playback.

## Sony and Insta360 Wi-Fi outputs

Verified Wi-Fi cameras now have registry IDs that survive disconnect. The bookmark store keeps only hashed adapter references, labels, and supported action IDs. It keeps no Wi-Fi passwords. Sony registers when its camera API reports usable capture actions. The X4 registers after its existing identity and state check. Reconnecting still requires the existing Sony QR or X4 Wi-Fi flow. Saved Sony controls remain visible in Devices, with a forget option when disconnected.

Direct capture, recording, and supported mode mappings use the same assignment engine as DJI. Wi-Fi routine steps use the same boundary, including X4 presets. The Wi-Fi adapter invokes its existing transport only if the registered target is the camera currently linked. Existing Sony API availability, Wi-Fi connection fences, camera mode checks, routine deadlines and cancellation remain enforced in the camera adapters and service.

## Navigation and contextual settings

The primary destinations are Devices, Assignments, Routines and Settings. Routines lists the current profile’s saved routines with Run and Edit controls. It preserves immediate execution, countdowns, scheduled starts, and camera recording triggers through the existing editor and runner. Settings opens Ride sessions, and a ride notification opens the same screen. Back returns from Ride sessions to Settings, and the Settings tab stays selected while the ride screen is open.

Sony pairing recovery and grip control options now live in the Sony input card. Saved-camera settings, device information, sleep and experimental zoom now live under the DJI output. Both device settings groups start collapsed. The Android navigation probe checks the four tab labels, direct Routines access, ride access through Settings, Back, and direct entry from the ride notification. The debug and instrumentation APKs assembled and all 952 unit tests passed. The isolated Android 37 emulator crashed twice before completing boot, so the navigation probe still needs a device run.

## Capability-driven assignments

Assignments lists registered inputs and displays their reported controls and gestures. The same picker opens from a saved input's device details and from Test controls. Sony grips, Casio watches, Android HID and Gadgetbridge can choose direct actions from registered camera and media outputs. Parameterized actions such as X4 presets and integrations that require configuration remain in the routine editor. The picker displays a saved assignment even when its output is unavailable.

A direct assignment stores its trigger and output by opaque device IDs in the current named profile. It takes precedence after the existing input eligibility and dry-run checks. Choosing Use profile mapping removes that override and exposes the existing legacy mapping. Profile copies in this installation preserve these bindings, and portable exports omit local device IDs. The selected output receives the adapter request, and resuming from a changed camera link still requires a fresh press. Action sharing applies to these direct assignments alongside routine sharing.

One trigger can now dispatch to several outputs. An ordered list of up to 16 distinct devices is saved with a version marker. Existing single-output records remain readable. The assignment editor stages changes in a draft until Save. Each output has an independent delivery result, and cancellation or an error from one adapter leaves other outputs eligible. The existing confirmation cue plays once when an output first reports success.

The local Android phone is a bidirectional device. The same picker edits its four on-screen controls and exposes its flashlight and OpenBridge Do Not Disturb actions. The flashlight choices require Android to report flash hardware. The output screen still hosts the physical tap targets, and Test a button can observe a tap without running its assignment. Older per-button mappings remain the fallback when no direct assignment is saved.

Saved routines are actions on an OpenBridge endpoint in the same picker. An adapter resolves a routine by ID in the active profile. Renaming it changes its label and preserves the link. A deleted routine leaves an unavailable action in the direct assignment so that a later press cannot silently run the old profile mapping. Local profile copies retain direct links. Portable files still omit device-bound assignments. Configured inputs can reach the existing OBS, Tasker, USB microphone, Wake-on-LAN, ride and camera preset steps by running a saved routine.

The assignment engine binds registered output capabilities to adapters. Camera, media, phone and routine actions use the same adapter boundary. Existing camera and desktop adapters keep their connection checks. A routine assigned this way reports its terminal outcome after the runner completes, fails, times out or cancels. A routine with a sent-only step reports Sent, even when its other steps were confirmed. The existing runner still blocks concurrent routines and applies each step’s timeout and failure policy.

## Bluetooth inspection

Settings offers a local Bluetooth inspector for devices being evaluated. It runs a bounded foreground scan and shows the advertised services, manufacturer and service data lengths, and fingerprints of changes in the observed packet. Opening a device exposes an explicit service-discovery action for connectable advertisements. On an unpaired device, a user can choose one characteristic that exposes a notification or indication descriptor and compare repeated sample fingerprints. Only the standard client configuration descriptor is written for that subscription. The inspector requests Android's Nearby devices permission and ends the scan or connection when closed or backgrounded. It does not create a registration, save packet contents, dispatch assignments, or try to pair with the device. An observed fingerprint is diagnostic evidence and is not an assignable control. [Android BLE scanning](https://developer.android.com/develop/connectivity/bluetooth/ble/find-ble-devices) · [Android GATT API](https://developer.android.com/reference/android/bluetooth/BluetoothGatt)

## Galaxy upgrade evidence

On December 8, 2026, the Galaxy accepted the matching-signed Code130 discovery build in place. APK readback matched SHA-256 `80f0f0591460af8aa597d3c464f8b23d5a6d43f621fdf3104a26f0c073546714`. The active profile and previously visible input devices carried across the upgrade. The Add devices control opened both role-specific discovery lists. Debug tests passed 946 cases, and the minified release assembled with its release lint checks. This smoke test did not pair a peripheral, perform a camera action, or verify a physical HID press.

The matching-signed Code131 build replaced Code130 in place. APK readback matched SHA-256 `64b18bb86983c05d975866b1d27413e1d5f7c8019a538f783ef542176af8896c`. The active profile and visible inputs carried over. The Galaxy opened both discovery lists, the Casio assignment editor, Routines, and Ride sessions from Settings and its notification route. One draft held two different outputs for the same Casio gesture. The picker hid the output already added and Cancel preserved the original mapping. The release passed minification and fatal release lint. The 956 unit tests included versioned assignment persistence and independent outcome handling. The local Bluetooth inspector adds three sample tests for a total of 959 passing tests. It was built after the Galaxy's Code131 APK.

A separate fresh install on the Galaxy showed no preset input cards and exercised the inspector's permission, scan and close controls. The Mac test peripheral reported starting its advertisement, but it did not appear in the Galaxy's list. Bluetooth service discovery and notification reception still need an end-to-end device test.

On Code131, the DualSense registered stick presses in Test a button. Cross then ran a two-output assignment with Android Play or pause and Mac Volume down. Spotify paused through the WH‑CH730N, and its own playback button resumed Spotify. OpenBridge reported the phone dispatch and the unavailable Mac separately. After Bluetooth pairing, OpenBridge's on-screen computer control decreased the Mac's volume and the baseline was restored. Android no longer reported the DualSense during the connected-Mac repeat, so both outputs responding to the same live press remains unverified. The Casio was unavailable.

The next local build passed 962 unit tests. In a separate Galaxy install, Phone button 1 saved one native phone action and one routine in the shared picker. Test a button identified the tap without running the assignment. A live tap reported separate acknowledgments for the phone action and the completed routine. The test used an isolated Do Not Disturb rule namespace with no rule to change. The separate debug package and its permission were removed afterward. The primary installation was on Code131 at that checkpoint.

Code133 adds Test controls to saved input details. A scoped test keeps the selected device's identity with the detected control. Assignments stay paused throughout the test, and Done testing returns to the device. Settings retains the general test and keeps recent results with an independent status for each output. Confirmed results require readback or an explicit completion report.

Code133 passed 986 unit tests, minified release assembly and release lint. Two Galaxy instrumentation checks passed in a separate install, including saving an assignment from the scoped test while actions were paused. The matching-signed in-place update from Code131 kept the original install identity and the active profile. The APK read from the Galaxy matched the signed artifact byte for byte. Physical peripheral presses on Code133 still need verification.

## Remaining acceptance gates

1. The Sony fixture covers decoding, repeated writes, dry run, link loss without replay, and acknowledged recording start and stop. A separate Casio fixture verifies mode-aware routing and receipt forwarding. The in-place upgrade passed the profile and Devices smoke test. Repeat the mapped actions on physical hardware.
2. Extend versioned registration beyond Sony, Casio, DJI and explicitly added HID devices. Bring explicit BLE and Wi-Fi discovery into the common discovery lifecycle. Generate the remaining device lists, actions and contextual settings from adapter capabilities. Verify a fresh Android install and live add flows for each supported transport.
3. Move remaining inputs and outputs incrementally. Preserve existing rules for multiple assignments and user-selected action sharing. Add recovery, isolation, cancellation and loop tests at the shared execution boundary.
4. Move routines, profile editing and diagnostics onto the common model. Audit gallery and editor removal separately using a preserved legacy transfer fixture and Cameraderie handoff.
5. Verify Android permission and background limits. Communicate unsupported proprietary protocols. Verify Bluetooth inspector service discovery and notification observation on a physical Android device with an available BLE peripheral.

## Reference designs and provenance

- Gadgetbridge associates device matching and settings with coordinators, then renders typed device settings using a reusable view. This informs contextual OpenBridge settings. [Device coordinator](https://github.com/Freeyourgadget/Gadgetbridge/blob/master/app/src/main/java/nodomain/freeyourgadget/gadgetbridge/devices/DeviceCoordinator.java) · [Device settings](https://gadgetbridge.org/internals/development/project-overview/device-settings/)
- Alpha Remote documents native Sony camera control, companion association and notification controls. Its phone-to-camera path is a separate role from the GP‑VPT3-to-phone peripheral path, so its reconnect behavior cannot establish that the grip will reconnect. [Alpha Remote](https://github.com/Staacks/alpharemote) · [Release history](https://github.com/Staacks/alpharemote/releases)
- Nordic demonstrates how an inspector can report advertisements, service and characteristic metadata, notifications and event logs. OpenBridge's proposed inspector is limited to observation within Android permissions. [nRF Connect for Mobile](https://www.nordicsemi.com/Products/Development-tools/nRF-Connect-for-mobile?lang=en)
- Home Assistant separates device identity from individual capabilities and uses discovered unique IDs to avoid duplicate setup. These are reference patterns for OpenBridge's registry and discovery. [Device registry](https://contributors.home-assistant.io/core/integrations/device-registry/) · [Discovery](https://contributors.home-assistant.io/core/integrations/discovery/)

The new assignment logic uses OpenBridge's existing device code and original compatibility glue. No reference implementation code or assets were imported.

## Device controls and bridge core

The `:bridge-core` module holds device identities, capabilities, normalized input, assignments, and routine execution. Android adapters register their controls and actions and report results through the shared dispatcher. The assignment editor uses the same registered capabilities for all inputs.

Android digital controls can report single, double, triple, and long presses. A key with a single mapping responds on press. Multiple taps use Android’s timing window, and a hold is classified after release. The sequence keeps its first press time and is discarded if focus, the device connection, or routing changes. Controls reported through axes use one activation. Saved devices retain their last reported controls while disconnected.

The Android 12 USB fixture exercised separate press types, reconnected a previously saved keyboard, and verified a profile change cancels a pending tap. Test controls identified a double press with mapped actions paused. The assignment editor returned to the same control list after editing and kept keyboard groups expanded after testing.
