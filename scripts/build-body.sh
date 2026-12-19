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
# GBox ships arm-only native libs, so the body package is arm-only:
# only the arm builds of liblspatch.so, and no x86 entries in the
# metaloader's instruction-set map. The stock patcher adds one
# library per entry in its ARCHES set and fails when a library is
# missing from its jar, so make-arm-patcher.py drops the x86
# libraries, shrinks ARCHES to the two arm entries, and removes the
# x86 / x86_64 entries from the metaloader map. Verified 2026-12-19:
# the resulting package has the normal layout, installs over the
# previous body, and on an x86_64 host the metaloader lookup returns
# nothing and stops there (expected; arm devices use arm64-v8a).
python3 scripts/make-arm-patcher.py "$LSPATCH_JAR" build/lspatch-arm.jar
rm -f build/body/*-lspatched.apk
java -jar build/lspatch-arm.jar -f -m build/lspbox-framework.apk \
  -k "$KEYSTORE" "$KS_PASS" "$ALIAS" "$KEY_PASS" \
  -o build/body build/gbox-patched.apk
mv build/body/*-lspatched.apk build/lspbox-gbox.apk
"$BT/apksigner" verify build/lspbox-gbox.apk
sha256sum build/lspbox-gbox.apk
