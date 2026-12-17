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
java -jar "$LSPATCH_JAR" -f -m build/lspbox-framework.apk \
  -k "$KEYSTORE" "$KS_PASS" "$ALIAS" "$KEY_PASS" \
  -o build/body build/gbox-patched.apk
mv build/body/*-lspatched.apk build/lspbox-gbox.apk
# LSPatch signs v2 only; some vendor installers reject that as a
# missing developer certificate. Re-sign with v1+v2+v3 together.
"$BT/zipalign" -f 4 build/lspbox-gbox.apk build/lspbox-gbox-aligned.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:"$KS_PASS" \
  --ks-key-alias "$ALIAS" --key-pass pass:"$KEY_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true \
  --v3-signing-enabled true --min-sdk-version 21 \
  --out build/lspbox-gbox.apk build/lspbox-gbox-aligned.apk
"$BT/apksigner" verify -v --min-sdk-version 21 build/lspbox-gbox.apk
sha256sum build/lspbox-gbox.apk
