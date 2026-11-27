#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tools_dir="${MLWATCH_TOOLS:-/workspace/mlwatch-tools}"
signing_dir="${MLWATCH_SIGNING_DIR:-/workspace/mlwatch-signing}"
adb_bin="${MLWATCH_ADB:-adb}"
device="${MLWATCH_DEVICE:-emulator-5554}"
build_tools="$tools_dir/android-15"
platform="$tools_dir/android-35/android.jar"
mkdir -p build/android-smoke/classes build/android-smoke/dex
"$build_tools/aapt2" link -o build/android-smoke/base.apk \
    --manifest tests/android/AndroidManifest.xml -I "$platform" --min-sdk-version 28 --target-sdk-version 35
java -jar "$tools_dir/ecj.jar" -8 -warn:none -bootclasspath "$platform" \
    -classpath "$build_tools/core-lambda-stubs.jar" -d build/android-smoke/classes tests/android/AndroidSmoke.java
find build/android-smoke/classes -name '*.class' > build/android-smoke/classfiles.txt
"$build_tools/d8" --lib "$platform" --min-api 28 --output build/android-smoke/dex @build/android-smoke/classfiles.txt
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('build/android-smoke/base.apk', 'a') as apk:
    apk.write('build/android-smoke/dex/classes.dex', 'classes.dex')
PY
"$build_tools/zipalign" -f 4 build/android-smoke/base.apk build/android-smoke/aligned.apk
"$build_tools/apksigner" sign --ks "$signing_dir/release.keystore" \
    --ks-pass "file:$signing_dir/release.password" --ks-key-alias mlwatch \
    --out build/android-smoke/test.apk build/android-smoke/aligned.apk
"$adb_bin" -s "$device" install --no-streaming --no-incremental -r build/mlwatch-release.apk
"$adb_bin" -s "$device" install --no-streaming --no-incremental -r build/android-smoke/test.apk
sdk_level=$("$adb_bin" -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')
if (( sdk_level >= 33 )); then
    "$adb_bin" -s "$device" shell pm grant ru.loxylon.mlwatch android.permission.POST_NOTIFICATIONS
fi
"$adb_bin" -s "$device" shell am instrument -w \
    ru.loxylon.mlwatch.smoke/ru.loxylon.mlwatch.smoke.AndroidSmoke > build/android-smoke/result.txt
cat build/android-smoke/result.txt
python3 - <<'PY'
from pathlib import Path
result = Path('build/android-smoke/result.txt').read_text()
assert 'MLWATCH_SMOKE=PASS' in result and 'INSTRUMENTATION_CODE: -1' in result, result
PY
