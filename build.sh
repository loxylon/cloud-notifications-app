#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
tools_dir="${MLWATCH_TOOLS:-/workspace/mlwatch-tools}"
build_tools="$tools_dir/android-15"
platform="$tools_dir/android-35/android.jar"
signing_dir="${MLWATCH_SIGNING_DIR:-/workspace/mlwatch-signing}"
variant="${1:-debug}"
if [[ "$variant" != debug && "$variant" != release ]]; then
    echo 'Usage: bash build.sh [debug|release]' >&2
    exit 2
fi
python3 - <<'CLEAN'
import shutil
import pathlib
import xml.etree.ElementTree as ET
for name in ['generated', 'classes', 'dex', 'test-classes']:
    shutil.rmtree('build/' + name, ignore_errors=True)
pathlib.Path('build').mkdir(exist_ok=True)
ET.register_namespace('android', 'http://schemas.android.com/apk/res/android')
manifest = ET.parse('app/src/main/AndroidManifest.xml')
manifest.getroot().set('package', 'ru.loxylon.mlwatch')
manifest.write('build/AndroidManifest.xml', encoding='utf-8', xml_declaration=True)
CLEAN
mkdir -p build/generated build/classes build/dex build/test-classes "$signing_dir"
"$build_tools/aapt2" compile --dir app/src/main/res -o build/resources.zip
"$build_tools/aapt2" link -o build/base.apk --manifest build/AndroidManifest.xml \
    -I "$platform" --java build/generated --min-sdk-version 28 --target-sdk-version 35 --version-code 3 --version-name 1.2.0 build/resources.zip
java -jar "$tools_dir/ecj.jar" -8 -warn:none -bootclasspath "$platform" \
    -classpath "$build_tools/core-lambda-stubs.jar" -d build/classes \
    app/src/main/java/ru/loxylon/mlwatch/*.java build/generated/ru/loxylon/mlwatch/R.java
find build/classes -name '*.class' > build/classfiles.txt
"$build_tools/d8" --lib "$platform" --min-api 28 --output build/dex @build/classfiles.txt
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('build/base.apk', 'a') as apk:
    apk.write('build/dex/classes.dex', 'classes.dex')
PY
"$build_tools/zipalign" -f 4 build/base.apk build/aligned.apk
if [[ "$variant" == release ]]; then
    python3 - "$signing_dir" <<'KEY'
import os, pathlib, secrets, sys
root = pathlib.Path(sys.argv[1])
password = root / 'release.password'
key = root / 'release.keystore'
if key.exists() and not password.exists():
    raise SystemExit('Restore the release password file before signing.')
if not password.exists():
    descriptor = os.open(password, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, 'w') as stream:
        stream.write(secrets.token_urlsafe(48))
KEY
    if [ ! -f "$signing_dir/release.keystore" ]; then
        keytool -genkeypair -keystore "$signing_dir/release.keystore" \
            -storepass:file "$signing_dir/release.password" -keypass:file "$signing_dir/release.password" \
            -alias mlwatch -keyalg RSA -keysize 3072 -validity 10000 \
            -dname 'CN=ML Watch,O=Loxylon,C=RU' -noprompt
    fi
    "$build_tools/apksigner" sign --ks "$signing_dir/release.keystore" \
        --ks-pass "file:$signing_dir/release.password" --ks-key-alias mlwatch \
        --out build/mlwatch-release.apk build/aligned.apk
else
    if [ ! -f "$signing_dir/debug.keystore" ]; then
        keytool -genkeypair -keystore "$signing_dir/debug.keystore" -storepass android \
            -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 \
            -validity 10000 -dname 'CN=Android Debug,O=Android,C=US' -noprompt
    fi
    "$build_tools/apksigner" sign --ks "$signing_dir/debug.keystore" --ks-pass pass:android \
        --out build/mlwatch-debug.apk build/aligned.apk
fi
"$build_tools/apksigner" verify --verbose "build/mlwatch-$variant.apk"
java -jar "$tools_dir/ecj.jar" -8 -warn:none \
    -classpath "build/classes:$tools_dir/json.jar:$platform" -d build/test-classes tests/Contracts.java
java -cp "build/test-classes:build/classes:$tools_dir/json.jar:$platform" ru.loxylon.mlwatch.Contracts
