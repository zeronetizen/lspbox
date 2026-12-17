#!/usr/bin/env bash
# usage: build-apk.sh <src-dir> <manifest> <assets-dir|-> <out-apk> <keystore> <ks-pass> <alias> <key-pass> [extra-src-dir]
set -e
SRC=$1; MANIFEST=$2; ASSETS=$3; OUT=$4; KS=$5; KSP=$6; ALIAS=$7; KP=$8; EXTRA=${9:-}
SDK=$ANDROID_HOME
BT=$SDK/build-tools/34.0.0
PLAT=$SDK/platforms/android-34/android.jar
WORK=$(mktemp -d)
mkdir -p "$WORK/classes" "$WORK/dex"
javac --release 17 -encoding UTF-8 -cp "$PLAT" -d "$WORK/classes" \
  $(find "$SRC" $EXTRA -name '*.java')
$BT/d8 --lib "$PLAT" --output "$WORK/dex" $(find "$WORK/classes/com" -name '*.class')
if [ "$ASSETS" != "-" ]; then AOPT="-A $ASSETS"; else AOPT=""; fi
$BT/aapt2 link -o "$WORK/unsigned.apk" -I "$PLAT" --manifest "$MANIFEST" $AOPT
(cd "$WORK/dex" && zip -q "$WORK/unsigned.apk" classes.dex)
$BT/zipalign -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
$BT/apksigner sign --ks "$KS" --ks-pass pass:"$KSP" --ks-key-alias "$ALIAS" \
  --key-pass pass:"$KP" --out "$OUT" "$WORK/aligned.apk"
$BT/apksigner verify "$OUT"
sha256sum "$OUT"
