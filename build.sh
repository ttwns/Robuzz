#!/bin/sh
# Build the demo APK without Gradle (aapt2 + javac + d8 + apksigner), then install it.
# usage: ./build.sh [--no-install]   -> out/robuzz-<versionName>.apk (-debug when signed with the debug key)
set -e
[ $# -le 1 ] || { echo "usage: ./build.sh [--no-install]"; exit 2; }
[ $# -eq 0 ] || [ "$1" = "--no-install" ] || { echo "usage: ./build.sh [--no-install]"; exit 2; }
case "$1" in
    "") INSTALL=1 ;;
    --no-install) INSTALL= ;;
    *) echo "usage: ./build.sh [--no-install]"; exit 2 ;;
esac
cd "$(dirname "$0")"
JDK=${JDK:-/opt/homebrew/opt/openjdk@17}
SDK=${ANDROID_SDK:-$HOME/Library/Android/sdk}
BT=$SDK/build-tools/35.0.1
JAR=$SDK/platforms/android-35/android.jar
VER=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)
[ -n "$VER" ] || { echo "no versionName in AndroidManifest.xml"; exit 1; }
APK=out/robuzz-$VER.apk
rm -rf out
mkdir -p out/classes
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link --manifest AndroidManifest.xml -I "$JAR" -A assets -o out/base.apk out/res.zip
"$JDK/bin/javac" --release 11 -cp "$JAR" -d out/classes $(find src -name '*.java')
JAVA_HOME="$JDK" "$BT/d8" --release --min-api 29 --lib "$JAR" --output out $(find out/classes -name '*.class')
(cd out && cp base.apk unsigned.apk && zip -q unsigned.apk classes.dex)
"$BT/zipalign" -f 4 out/unsigned.apk out/aligned.apk
# Release key (one key per app, kept outside the repo); falls back to the debug key on a machine without it.
# An APK signed with one key cannot update an install signed with the other: uninstall first.
KS=${ROBUZZ_KS:-$HOME/keys/robuzz.jks}
if [ -f "$KS" ]; then
    set -- --ks "$KS" --ks-key-alias robuzz --ks-pass "file:${ROBUZZ_KS_PASS:-$HOME/keys/robuzz.pass}"
else
    echo "no $KS: signing with the debug key"
    set -- --ks "$HOME/.android/debug.keystore" --ks-pass pass:android
    APK=out/robuzz-$VER-debug.apk
fi
JAVA_HOME="$JDK" "$BT/apksigner" sign "$@" --out "$APK" out/aligned.apk
echo "built $APK"
[ -z "$INSTALL" ] || adb install -r "$APK"
