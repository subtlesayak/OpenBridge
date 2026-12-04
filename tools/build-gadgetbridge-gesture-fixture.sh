#!/bin/sh
set -eu

if [ "$#" -ne 1 ]; then
    echo "Usage: sh tools/build-gadgetbridge-gesture-fixture.sh /absolute/path/fixture.apk" >&2
    exit 2
fi
case "$1" in
    /*.apk) output="$1" ;;
    *) echo "Use an absolute APK output path." >&2; exit 2 ;;
esac
if [ -e "$output" ]; then
    echo "The output APK already exists." >&2
    exit 2
fi

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
android_jar="$ANDROID_HOME/platforms/android-37.2/android.jar"
build_tools="$ANDROID_HOME/build-tools/37.0.0"
fixture_dir=$(mktemp -d)
trap 'rm -rf "$fixture_dir"' EXIT
mkdir "$fixture_dir/classes" "$fixture_dir/dex"

cat > "$fixture_dir/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="nodomain.freeyourgadget.gadgetbridge">
    <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="31" />
    <permission
        android:name="nodomain.freeyourgadget.gadgetbridge.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        android:protectionLevel="signature" />
    <uses-permission android:name="nodomain.freeyourgadget.gadgetbridge.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
    <application android:label="OpenBridge emulator gesture fixture">
        <receiver android:name=".OpenBridgeGestureFixture" android:exported="true" />
    </application>
</manifest>
XML

cat > "$fixture_dir/OpenBridgeGestureFixture.java" <<'JAVA'
package nodomain.freeyourgadget.gadgetbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public final class OpenBridgeGestureFixture extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent relay) {
        if (!Build.HARDWARE.startsWith("ranchu")
                || !"app.gripbridge.fixture.RELAY_GESTURE".equals(relay.getAction())) {
            return;
        }
        String action = relay.getStringExtra("action");
        if (action == null || !action.startsWith("app.gripbridge.gadgetbridge.button.")) return;
        context.sendBroadcast(new Intent(action).setPackage("app.gripbridge")
            .putExtra("button_id", relay.getIntExtra("button_id", -1)));
    }
}
JAVA

"$JAVA_HOME/bin/javac" --release 17 -classpath "$android_jar" -d "$fixture_dir/classes" \
    "$fixture_dir/OpenBridgeGestureFixture.java"
"$build_tools/d8" --min-api 31 --lib "$android_jar" --output "$fixture_dir/dex" \
    "$fixture_dir/classes/nodomain/freeyourgadget/gadgetbridge/OpenBridgeGestureFixture.class"
"$build_tools/aapt2" link -o "$fixture_dir/unsigned.apk" --manifest "$fixture_dir/AndroidManifest.xml" -I "$android_jar"
(cd "$fixture_dir/dex" && zip -q "$fixture_dir/unsigned.apk" classes.dex)
"$build_tools/zipalign" -f 4 "$fixture_dir/unsigned.apk" "$fixture_dir/aligned.apk"
"$build_tools/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --v4-signing-enabled false --out "$fixture_dir/signed.apk" "$fixture_dir/aligned.apk"
"$build_tools/apksigner" verify "$fixture_dir/signed.apk"
cp "$fixture_dir/signed.apk" "$output"
printf '%s\n' "$output"
