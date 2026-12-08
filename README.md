# OpenBridge

**Use the buttons you already own to control your cameras, phone, and computer.**

OpenBridge runs on your Android phone. Connect a watch, grip, or controller, pick a button, and choose what it does. You can take a DJI photo from a Sony grip, turn on the phone’s flashlight from a Casio watch, or make one press run several actions in order.

[Download the signed Android preview](https://github.com/subtlesayak/OpenBridge/releases/latest) · [Changelog](CHANGELOG.md) · [Device-to-device examples](#device-to-device-use-cases)

The current signed preview is Code133. Requires Android 12 or later.

## What is OpenBridge good for?

- **Control a camera from where you’re standing.** Take a photo, switch modes, or start and stop recording. Use a watch, grip, controller, or one of four buttons on the phone.
- **Run several actions with one press.** Put your usual steps in a routine in the order you want. Use named profiles to switch between sets of button assignments.
- **Control playback and mark moments on a ride.** Save a Spotify song from your watch. Add a ride highlight while the screen is off and use its timestamp to find the moment in your footage.

## Device-to-device use cases

Each row is an example assignment. You choose what each button does in your active profile.

| Input | Output | What was verified |
| --- | --- | --- |
| Sony GP‑VPT3 MOVIE | DJI Osmo Action 6 + Galaxy + Mac | One physical press took a DJI photo and paused playback on both the phone and the Mac. |
| Casio ABL‑100WEG FIND | Insta360 X4 | A hold took one confirmed photo with the X4 in Photo mode. |
| DualSense buttons | Insta360 X4 | Physical presses took a photo, selected Photo or Video, started and stopped a clip, and applied a Timelapse preset with camera readback. |
| OpenBridge phone button | Insta360 X4 | A tap on the Galaxy selected Video mode and received the camera’s acknowledgment. |
| Casio ABL‑100WEG FIND | Galaxy flashlight | A physical hold turned on the flashlight with the phone locked. |
| Casio ABL‑100WEG CNCT | Spotify or Galaxy voice notes | A hold saved the current Spotify song. In a separate screen-off test, two holds started and saved a voice note. |
| Supported Gadgetbridge gesture | Saved Android media routine | A signed test sender ran Previous song once on a locked Android 12 emulator. A physical watch test is pending. |

## Set up your first button

1. Install the [signed preview APK](https://github.com/subtlesayak/OpenBridge/releases/latest). Earlier previews signed with the same certificate can update in place.
2. Open **Devices**, tap **+**, and choose **Input device** to add your remote. Add a camera or computer with **Output device**. Phone controls and phone media are available on the built-in phone.
3. Open your saved input in **Devices → Inputs** and select **Test controls**. Press a button on that device. OpenBridge shows its control while assignments are paused.
4. Tap **Assign** beside the detected control, then choose an output and action. Use **Add output** for another destination. Tap **Save**, then **Done testing** to use the assignment.

Use **Settings → Test a button** to listen for any input. The four on-screen buttons are under **Devices → Outputs → Phone controls**. After adding an OBS Studio connection, choose **Start recording** or **Stop recording** from its device controls, an assignment, or a routine.

Use **Assignments** to review saved controls and **Routines** for reusable action sequences. **Settings → Latest activity → Recent assignment results** shows each destination and whether its action was sent, acknowledged, confirmed, failed, or left unconfirmed. A result is confirmed when the output reports the expected state.

## Profiles, routines, and compatibility

Use **Routines → Action sharing** to let several inputs reuse an action or routine. Phone buttons use the same picker as connected inputs. Portable profile files carry routines and profile mappings. When an import shows **Reassign**, choose the local destination again. Assignments tied to specific registered devices stay on the original installation.

Start a routine from a button, **Run now**, a countdown, a schedule, or a confirmed DJI recording event. Set a timeout and a stop-or-continue choice for each step. Android alarm access enables clock-time wake-up for an armed routine. An app shortcut requested while the phone is locked uses a tap-to-open notification.

Ride logs and GPX, CSV, or JSON exports are under **Settings → Ride sessions**.

Camera controls depend on what the selected model reports. The DJI Osmo Action 6 and Insta360 X4 have physical capture results. Sony Wi-Fi actions are available when the camera advertises them. DJI Action 4, Action 5 Pro, and Osmo 360 profiles await hardware verification.

Android reports standard controller and keyboard input while OpenBridge has focus. **Settings → Inspect nearby Bluetooth devices** shows advertisements and exposed service details. Assigning controls requires a supported adapter.

For a compatible Gadgetbridge watch, open **Devices → + → Input device** and choose the Gadgetbridge guide. Copy the broadcast action into Gadgetbridge’s **Broadcast message to send**, enable **Send broadcast** for the gesture, and assign a saved routine. A directly paired Casio uses its own OpenBridge input. [Gadgetbridge button documentation](https://gadgetbridge.org/internals/automations/intents-gadget/#huami-gadgets-with-a-button)

## Cameraderie

[Cameraderie](https://github.com/subtlesayak/cameraderie) handles live view, camera galleries, verified imports, editing, and matching footage to ride markers. OpenBridge handles inputs, device actions, routines, and ride telemetry. Both apps share DJI Bluetooth discovery and camera-control modules. Each manages its own camera sessions.

## Build from source

Use JDK 21, Android SDK 37.2, and the checksum-pinned Gradle 9.6.0 wrapper. OpenBridge targets API 37 and supports API 31 and later.

```sh
./gradlew --max-workers=2 --dependency-verification strict :app:testDebugUnitTest :app:assembleDebug
```

Run one Gradle build at a time. Keep signing material and local configuration outside the repository.

[Third-party notices](THIRD_PARTY_NOTICES.md) · [Architecture and verification](docs/UNIVERSAL_DEVICE_REFACTOR.md) · [Implementation provenance](docs/IMPLEMENTATION_PROVENANCE.md) · [Insta360 OSC reference](https://github.com/Insta360Develop/Insta360_OSC) · [Report an issue](https://github.com/subtlesayak/OpenBridge/issues/new)
