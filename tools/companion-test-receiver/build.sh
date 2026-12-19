#!/bin/sh
# Builds GNEventLog.apk (test receiver for companion events) without Gradle.
set -e
cd "$(dirname "$0")"
BT=C:/Claude/tools/android-sdk/build-tools/android-14
PJ=C:/Claude/tools/android-sdk/platforms/android-34/android.jar
rm -rf build && mkdir -p build/gen build/obj build/dex
"$BT/aapt2.exe" compile --dir res -o build/res.zip
"$BT/aapt2.exe" link -o build/unsigned.apk -I "$PJ" --manifest AndroidManifest.xml --java build/gen --min-sdk-version 26 --target-sdk-version 33 build/res.zip
javac -source 8 -target 8 -encoding UTF-8 -classpath "$PJ" -d build/obj $(find src build/gen -name '*.java') 2>&1 | grep -v "bootstrap classpath\|source value 8\|target value 8\|To suppress\|^warning\|^[0-9] warning" || true
"$BT/d8.bat" --release --lib "$PJ" --min-api 26 --output build/dex $(find build/obj -name '*.class')
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign.exe" -f -p 4 build/unsigned.apk build/aligned.apk
[ -f test.keystore ] || keytool -genkeypair -keystore test.keystore -storepass eventlog -keypass eventlog -alias k -keyalg RSA -keysize 2048 -validity 10000 -dname CN=GNEventLog >/dev/null 2>&1
"$BT/apksigner.bat" sign --ks test.keystore --ks-pass pass:eventlog --key-pass pass:eventlog --out build/GNEventLog.apk build/aligned.apk
echo BUILD OK
