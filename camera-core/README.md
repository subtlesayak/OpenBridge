# Shared camera module

OpenBridge and Cameraderie use `:camera-core` for the DJI protocol and
`:camera-dji-ble` for Android discovery, connection, and reconnect over
Nordic BLE 2.11.0. The libraries use built-in Kotlin, compile SDK 37.2,
and min SDK 31. Each consuming build supplies the Android Gradle Plugin.
The protocol sources have no Android runtime dependencies.

Both repos can build with bundled library snapshots. To verify the same
source revision in both apps, point Cameraderie at the OpenGrip checkout.
From an adjacent Cameraderie checkout, run:

```sh
./gradlew --max-workers=2 -PcameraModulesDir=../OpenGrip :app:testDebugUnitTest :app:assembleDebug
```

The property takes the parent directory of both modules. Each app already
depends on `:camera-dji-ble`, which exposes the protocol API through
`:camera-core`. Keep both bundled snapshots together when updating them.

The first shared adapter covers DJI control. `DjiProtocol` and `DjiFramer`
encode and decode wire frames. `DjiSession` manages protocol authorization,
status, shutter, recording, and delivery confirmation. `DjiGattSetup` tracks
the current transport connection through subscription and readiness.
`CameraProfiles`, `CameraStatus`, and `DjiFirmwareInfo` expose model,
recording, and version information. `RememberedCamera` accepts a caller-owned
bookmark store.

Construct `DjiCameraClient` on the Android main thread with the app context
and an app-private preference store dedicated to DJI control. Call
`scan()` and `connect()` for first-time selection or `connectSaved()` to
reconnect. Call `tick()` periodically while the client is in use and
`disconnect()` when the app releases the camera. Wait for authorization
and fresh camera status before enabling controls that require them. Wake
remains experimental.

The app owns permissions, its client's lifetime, and the decision to
release or reacquire the connection. OpenBridge and Cameraderie each
supply their own app-private `dji` preferences. Cameraderie owns gallery
browsing and transfer connections.

Callers that supply their own transport can use `DjiSession` directly.
Supply a clock and serialized writer, return completed writes on the
owner thread, and feed frames from the current connection only. Call
`disconnect()` when that connection ends.
