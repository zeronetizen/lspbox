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
# GBox ships arm-only native libs, so its process always runs as arm
# (translated on x86 hosts). The metaloader picks liblspatch.so by
# vmInstructionSet with no fallback, which on an x86 host selects the
# x86_64 build and dlopen fails on architecture mismatch. Replace the
# x86 payloads in the patcher jar with the arm builds so every path
# loads an arm library; real arm devices are unaffected.
python3 - "$LSPATCH_JAR" build/lspatch-arm.jar <<'PY'
import sys, zipfile
src, dst = sys.argv[1], sys.argv[2]
swap = {
    "assets/lspatch/so/x86_64/liblspatch.so":
        "assets/lspatch/so/arm64-v8a/liblspatch.so",
    "assets/lspatch/so/x86/liblspatch.so":
        "assets/lspatch/so/armeabi-v7a/liblspatch.so",
}
zin = zipfile.ZipFile(src)
arm = {name: zin.read(name) for name in swap.values()}
with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        data = arm[swap[item.filename]] if item.filename in swap \
            else zin.read(item.filename)
        zout.writestr(item, data)
print("lspatch jar: x86 payloads replaced with arm builds")
PY
rm -f build/body/*-lspatched.apk
java -jar build/lspatch-arm.jar -f -m build/lspbox-framework.apk \
  -k "$KEYSTORE" "$KS_PASS" "$ALIAS" "$KEY_PASS" \
  -o build/body build/gbox-patched.apk
mv build/body/*-lspatched.apk build/lspbox-gbox.apk
"$BT/apksigner" verify build/lspbox-gbox.apk
sha256sum build/lspbox-gbox.apk
