#!/usr/bin/env bash
# Build the GBox body package: framework runtime embedded into GBox.
# Usage: build-body.sh <gbox-base.apk> <lspatch.jar> <keystore> <ks-pass> <alias> <key-pass>
set -euo pipefail

BASE_APK=$1
LSPATCH_JAR=$2
KEYSTORE=$3
KS_PASS=$4
ALIAS=$5
KEY_PASS=$6

BT=$ANDROID_HOME/build-tools/34.0.0
PLAT=$ANDROID_HOME/platforms/android-34/android.jar

mkdir -p build/fw-classes build/fw-dex build/body
javac --release 17 -encoding UTF-8 -cp "$PLAT" -d build/fw-classes $(find framework/src -name '*.java')
"$BT/d8" --lib "$PLAT" --output build/fw-dex \
  $(find build/fw-classes -name '*.class' -path '*lspbox*')
"$BT/aapt2" link -o build/framework-unsigned.apk -I "$PLAT" \
  --manifest framework/AndroidManifest.xml -A framework/assets
(cd build/fw-dex && zip -q ../framework-unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/framework-unsigned.apk build/framework-aligned.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:"$KS_PASS" \
  --ks-key-alias "$ALIAS" --key-pass pass:"$KEY_PASS" \
  --out build/lspbox-framework.apk build/framework-aligned.apk

python3 scripts/patch-manifest.py "$BASE_APK" build/gbox-patched.apk \
  com.gbox.android.utils.installer.ApkInstallerActivity
# The body package carries the stock arm / arm64 builds of
# liblspatch.so plus our x86_64 build, so it also runs on an
# x86_64 host such as redroid. Compile our metaloader first: it
# loads the arm libraries with the app class loader as before, and
# the x86_64 library with the system class loader so it runs as
# host code. The stubapi Runtime declaration is compile-time only
# and is not packaged. make-host-patcher.py drops the x86 (32-bit)
# library, shrinks the patcher ARCHES set to the three carried
# entries, and swaps in our metaloader dex and x86_64 library.
# Verified 2026-12-19 on redroid (Android 14, x86_64): main
# process stays up, framework loads, main interface displays.
mkdir -p build/meta-classes build/meta-dex
javac -source 8 -target 8 -bootclasspath "$PLAT" -d build/meta-classes \
  metaloader/stubapi/java/lang/Runtime.java \
  metaloader/org/lsposed/lspatch/metaloader/LSPAppComponentFactoryStub.java
"$BT/d8" --lib "$PLAT" --output build/meta-dex \
  build/meta-classes/org/lsposed/lspatch/metaloader/LSPAppComponentFactoryStub.class
python3 scripts/make-host-patcher.py "$LSPATCH_JAR" build/lspatch-host.jar \
  build/meta-dex/classes.dex prebuilt/liblspatch-x86_64.so
rm -f build/body/*-lspatched.apk
java -jar build/lspatch-host.jar -f -m build/lspbox-framework.apk \
  -k "$KEYSTORE" "$KS_PASS" "$ALIAS" "$KEY_PASS" \
  -o build/body build/gbox-patched.apk
mv build/body/*-lspatched.apk build/lspbox-gbox.apk
"$BT/apksigner" verify build/lspbox-gbox.apk
sha256sum build/lspbox-gbox.apk
