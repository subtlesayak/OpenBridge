# Changelog

## Code134 control assignments preview · 2026-12-09

- See one row per physical control. Open it to assign the press types Android can detect. Test controls identifies supported gestures with mapped actions paused.
- Use a scrollable assignment editor with visible actions at larger text sizes. Ending a test returns to the control list with its groups still open.
- Restore direct device assignments from a portable profile by choosing local controls and outputs.
- Review affected assignments before forgetting a device. Add the same device again to recover its saved mappings.
- Open a saved computer or camera for its own direct controls. The separate bridge core handles registration, assignments, and routine execution.

## Code133 device setup preview · 2026-12-08

- Test controls from a saved input. The test identifies that device’s controls while assignments are paused, and Done testing returns to the device.
- Review independent results for each destination in Settings. OpenBridge distinguishes a sent command, a device acknowledgment, and a confirmed state change.
- Add saved device actions as routine steps with individual timeouts and failure policies. Supported USB receivers expose clipping controls. A configured OBS connection exposes recording start and stop.
- Keep saved computers and supported Wi-Fi cameras visible while disconnected so their assignments still identify the intended output.
- Open camera libraries and editing tools in Cameraderie. The signed OpenBridge release keeps the legacy library transfer export for migration.

## Code132 device assignments preview · 2026-12-08

- Find input and output devices through a shared discovery screen. Saved devices report their controls and compatible actions in Assignments.
- Assign one control to multiple outputs. Each output reports its own result, including a disconnected target.
- Use the same picker for phone buttons, native phone actions, saved routines, camera actions and media controls. Test a button identifies controls with assignments paused.
- Inspect nearby Bluetooth Low Energy advertisements and exposed service details from Settings. Notification observation remains experimental.
- Open Routines from the main navigation and Ride sessions from Settings.

OpenBridge previews use Android package `app.gripbridge`. This build uses version code 132 and supports Android 12 and newer.

## Code130 input and routine reliability preview · 2026-12-04

- Test a button shows each routine action and its destination. Clickers that Android reports as non-alphabetic keyboards can map Enter and Space separately.
- Casio hands-free actions require the armed physical gesture. Profile exports retain private shortcut types and prompt for local reassignment of phone numbers and websites.
- The X4 returns from Timelapse to Normal Video with confirmation. Sony Wi-Fi and X4 camera routines can use countdowns and clock schedules. A USB receiver disconnect during readback leaves the write unconfirmed.
- Clock-time routines use the next occurrence of the selected local time. Queued app shortcuts are canceled when their mapping changes.
- Ride exports retain the original highlight timestamp through GPS gaps. The GPX creator and track name use OpenBridge.

The release is an Android preview. The new build has emulator and automated verification. Galaxy and peripheral acceptance for these changes is pending.

## Code130 connected devices preview · 2026-12-04

- The main device lists show connected hardware. Use setup to reconnect saved devices.
- The chosen output setup opens above existing output controls.
- Test a button can preview all four phone slots and clears old results after a profile change.
- Imported routines show local destinations that need reassignment.

OpenBridge previews use the Android package `app.gripbridge`. These previews use version code 130 and require Android 12 or later.

## Code130 X4 and shared controls preview · 2 December 2026

- **Insta360 X4 over Wi-Fi.** Added a camera connection check, photo capture, separate recording start and stop, and Photo and Video mode actions. Saved presets apply settings advertised by the selected camera and confirm readback. Imported profiles retain preset values and ask for local camera reassignment.
- **Four phone buttons per profile.** Assign an on-screen button a direct camera or media action, or make it run a saved routine.
- **Shared actions.** Optionally let several physical inputs run one saved routine. Swap Casio CNCT and FIND holds. Phone actions include flashlight, OpenBridge’s Do Not Disturb rule, and app shortcuts. Locked app shortcuts use a tap-to-open notification.
- **Screen-off routines.** Added bounded countdowns, clock schedules, and triggers based on a confirmed DJI recording state. Android alarm access controls whether a clock schedule can wake an armed routine.
- **Setup and connection recovery.** Added a setup tour and clearer Sony grip labels. Improved Casio recovery, Sony advertising restart, keyboard focus handling, Mac link cleanup, USB receiver write checks, and Gadgetbridge duplicate filtering.

**Hardware evidence.** On signed Galaxy builds, a Casio FIND hold and a DualSense button each took an X4 photo. DualSense also switched shooting modes, started and stopped a clip, and applied a Timelapse preset with camera readback. A phone button selected Video mode. A separate test verified that a Casio FIND hold turned on the flashlight while the Galaxy was locked.

**Verification.** 922 JVM tests passed with strict dependency verification. Debug, instrumentation, and minified release APKs assembled. Release lint reported zero errors. The Android routine-sharing test compiled and still needs a runtime result. Physical sharing across remotes, Sony saved-bond reconnect, Casio TIME → ERR recovery, and a locked-Galaxy Gadgetbridge watch test remain open.

[Release and signed APK](https://github.com/subtlesayak/OpenBridge/releases/tag/v0.9.0-dev.130-x4-shared-controls)


## Code130 portable routines preview · 30 November 2026

- **Portable profiles.** Imported OBS and Wake-on-LAN steps require local setup. Imported USB microphone steps require an explicit receiver assignment. Exports omit device identifiers and credentials.
- **Casio.** Combined mappings show their configured destinations. Media actions stay tied to the session present at the original press. Lock-screen voice-note, call, and SOS actions require a fresh gesture after arming.
- **Ride highlights.** A direct Casio ride highlight keeps its input timestamp across a DJI Bluetooth disconnect. Profile and mapping changes discard older queued presses.
- **Sony grip and USB microphone.** The bridge retries transient advertising failures and handles Android's lost-key signal. Receiver settings wait for a fresh status reply. Saved-grip reconnect and microphone settings still need physical verification on this build.

**Verification.** 906 unit tests and 44 Android 12 native checks passed. Release lint reported zero errors.

[Release and signed APK](https://github.com/subtlesayak/OpenBridge/releases/tag/v0.9.0-dev.130-portable-routines)

## Code130 Spotify and routines preview · 30 November 2026

- **Spotify Like** saves the playing song to Liked Songs from a button or routine. Casio supports both lower-right short press and CNCT. A delayed routine stays tied to the song it started with. A second press keeps a saved song in Liked Songs.
- **Mapping confirmation** adds an optional sound for delivered commands. Choose the phone's default notification sound, the built-in chime, or a custom tone.
- **DJI routines** can take a photo on the active or an assigned camera in Photo mode. A reconnect or sleep cycle invalidates a prepared shutter step.
- **Ride routines** retain the original remote-input timestamp and stay tied to the ride they were armed for. USB microphone disconnects now resolve pending steps according to their configured failure policy.
- **Mapping previews** identify the actual player, camera, or computer. Supported Gadgetbridge button events can run saved routines.

**Verification.** The release source passed strict dependency verification, 895 JVM tests, debug and instrumentation assembly, minified release assembly, and release lint with zero errors. Android 12 passed 44 native checks. The matching-signed upgrade preserved the install identity and a saved CNCT photo assignment. All four tabs opened.

On the earlier Galaxy candidate, a physical Casio CNCT hold saved the playing Spotify song. A second hold left the same song saved. Physical verification of this APK, the shared photo routine across all three remotes, and supported USB microphone readback remains pending.

[Release and signed APK](https://github.com/subtlesayak/OpenBridge/releases/tag/v0.9.0-dev.130-spotify-routines)

## Code130 reliability preview · 30 November 2026

- Switching output modes within a named profile now disarms Casio hands-free actions and cancels pending phone shortcuts. Returning to the original mode leaves the action disarmed and any earlier confirmation expired.
- Disconnecting a USB microphone receiver clears its selection. A queued settings change and its result stay tied to that receiver.
- Clipping-control confirmation requires a complete, fresh status frame received after the write. The app discards any partial frame carried over from before the write.

**Verification.** Strict dependency verification, 884 JVM tests, debug, instrumentation and minified release assembly, and release lint passed. Android 12 passed 40 standard native checks and two Casio hands-free checks. The matching-signed emulator update preserved its named test profile and install identity. Physical USB settings writes and the reliability update on the Galaxy remain pending.

[Release and signed APK](https://github.com/subtlesayak/OpenBridge/releases/tag/v0.9.0-dev.130-reliability)

## Code130 Settings preview · 26 November 2026

- Added **Test a button** to Settings. It keeps listening across screens and shows Sony action and destination previews with dispatch paused.
- Added configurable profiles and ordered routines for camera capture, phone and Mac media, ride highlights, OBS, Wake-on-LAN, and optional Tasker actions.
- Added Casio CNCT voice notes, direct calls, and SOS texts with explicit arming and Android permissions.
- Added the bridge notification and Quick Settings tile, ride telemetry exports, and the Cameraderie camera and legacy-library handoff.
- Expanded Bluetooth camera profiles with DJI Action 4, Action 5 Pro, and Osmo 360. Action 6 remains the primary physically tested model.

**Verification.** The source snapshot passed 883 JVM tests with strict dependency verification. The signed preview matched the APK verified on the Galaxy. Screen-off Casio voice-note delivery and the Action 6 handoff were physically exercised during the Code130 build series. Calls, SOS texts, and the additional camera profiles remained pending.

[Release and signed APK](https://github.com/subtlesayak/OpenBridge/releases/tag/v0.9.0-dev.130)
