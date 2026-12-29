#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
BUILD_TOOLS="$SDK_DIR/build-tools/35.0.0"
ANDROID_JAR="$SDK_DIR/platforms/android-35/android.jar"
ZXING_JAR="$PROJECT_DIR/libs/zxing-core-3.4.1.jar"

VERSION_CODE="$(grep -oE 'android:versionCode="[0-9]+"' "$PROJECT_DIR/AndroidManifest.xml" | head -n1 | grep -oE '[0-9]+')"
VERSION_NAME="$(grep -oE 'android:versionName="[^"]+"' "$PROJECT_DIR/AndroidManifest.xml" | head -n1 | cut -d'"' -f2)"

OUT_DIR="$PROJECT_DIR/build"
GEN_DIR="$OUT_DIR/gen"
OBJ_DIR="$OUT_DIR/obj"
DEX_DIR="$OUT_DIR/dex"
SIGNING_PROPS="$PROJECT_DIR/signing.properties"
APK_UNSIGNED="$OUT_DIR/app-unsigned.apk"
APK_ALIGNED="$OUT_DIR/app-aligned.apk"
APK_FINAL="$PROJECT_DIR/QuickBeam-v${VERSION_NAME}.apk"

if [ ! -f "$SIGNING_PROPS" ]; then
  echo "ERROR: missing $SIGNING_PROPS (keep keystore credentials private in Google Drive / local disk)" >&2
  exit 1
fi

read_prop() {
  local key="$1"
  grep -E "^${key}=" "$SIGNING_PROPS" | head -n1 | cut -d'=' -f2- | tr -d '\r'
}

STORE_FILE="$(read_prop storeFile)"
STORE_PASS="$(read_prop storePassword)"
KEY_ALIAS="$(read_prop keyAlias)"
KEY_PASS="$(read_prop keyPassword)"
if [ "${STORE_FILE#/}" = "$STORE_FILE" ]; then
  KEYSTORE="$PROJECT_DIR/$STORE_FILE"
else
  KEYSTORE="$STORE_FILE"
fi

if [ ! -f "$KEYSTORE" ]; then
  echo "ERROR: keystore not found at $KEYSTORE" >&2
  exit 1
fi

rm -rf "$OUT_DIR"
mkdir -p "$GEN_DIR" "$OBJ_DIR" "$DEX_DIR" "$OUT_DIR/compiled_res"

PKG_NAME="com.quickbeam.share"
FIREBASE_OUT="$OUT_DIR/firebase"
MANIFEST_TO_LINK="$PROJECT_DIR/AndroidManifest.xml"
EXTRA_AAPT_LINK_ARGS=()
FIREBASE_JARS=()
FIREBASE_RES_ZIPS=()

if [ -f "$PROJECT_DIR/google-services.json" ] && [ -f "$PROJECT_DIR/scripts/setup_firebase.py" ]; then
  echo "0/6 Setting up Firebase Analytics & Crashlytics from google-services.json..."
  python3 "$PROJECT_DIR/scripts/setup_firebase.py" "$PROJECT_DIR" "$PKG_NAME" "$FIREBASE_OUT"
  if [ -f "$FIREBASE_OUT/AndroidManifest.xml" ]; then
    MANIFEST_TO_LINK="$FIREBASE_OUT/AndroidManifest.xml"
  fi
  if [ -f "$FIREBASE_OUT/extra_packages.txt" ]; then
    EXTRA_PKGS="$(cat "$FIREBASE_OUT/extra_packages.txt")"
    if [ -n "$EXTRA_PKGS" ]; then
      EXTRA_AAPT_LINK_ARGS+=(--extra-packages "$EXTRA_PKGS")
    fi
  fi
  if [ -d "$FIREBASE_OUT/jars" ]; then
    mapfile -t FIREBASE_JARS < <(find "$FIREBASE_OUT/jars" -name "*.jar" | sort)
  fi
fi

echo "1/6 Compiling resources with aapt2 (QuickBeam v${VERSION_NAME} / code ${VERSION_CODE})..."
"$BUILD_TOOLS/aapt2" compile --dir "$PROJECT_DIR/res" -o "$OUT_DIR/compiled_res/res.zip"
if [ -f "$FIREBASE_OUT/res_dirs.txt" ]; then
  idx=0
  while IFS= read -r rdir; do
    [ -d "$rdir" ] || continue
    idx=$((idx + 1))
    "$BUILD_TOOLS/aapt2" compile --dir "$rdir" -o "$OUT_DIR/compiled_res/fb_${idx}.zip"
    FIREBASE_RES_ZIPS+=("$OUT_DIR/compiled_res/fb_${idx}.zip")
  done < "$FIREBASE_OUT/res_dirs.txt"
fi

echo "2/6 Linking resources and generating R.java..."
"$BUILD_TOOLS/aapt2" link \
  -o "$APK_UNSIGNED" \
  -I "$ANDROID_JAR" \
  --manifest "$MANIFEST_TO_LINK" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  -0 ttf -0 otf \
  --java "$GEN_DIR" \
  --auto-add-overlay \
  "${EXTRA_AAPT_LINK_ARGS[@]}" \
  "$OUT_DIR/compiled_res/res.zip" \
  "${FIREBASE_RES_ZIPS[@]}"

echo "3/6 Compiling Java sources with ZXing..."
JAVAC_CP="$ANDROID_JAR:$ZXING_JAR"
for fjar in "${FIREBASE_JARS[@]}"; do
  JAVAC_CP="$JAVAC_CP:$fjar"
done
mapfile -t JAVA_FILES < <(find "$PROJECT_DIR/src" "$GEN_DIR" -name "*.java" | sort)
javac \
  --release 11 \
  -encoding UTF-8 \
  -cp "$JAVAC_CP" \
  -d "$OBJ_DIR" \
  "${JAVA_FILES[@]}"

echo "4/6 Converting bytecode + ZXing to DEX with d8..."
mapfile -t CLASS_FILES < <(find "$OBJ_DIR" -name "*.class" | sort)
"$BUILD_TOOLS/d8" \
  --release \
  --min-api 26 \
  --lib "$ANDROID_JAR" \
  --output "$DEX_DIR" \
  "${CLASS_FILES[@]}" \
  "$ZXING_JAR" \
  "${FIREBASE_JARS[@]}"

echo "5/6 Packaging classes.dex and aligning APK..."
(
  cd "$DEX_DIR"
  zip -q -u "$APK_UNSIGNED" classes*.dex
)
"$BUILD_TOOLS/zipalign" -f -p 4 "$APK_UNSIGNED" "$APK_ALIGNED"

echo "6/6 Signing APK with apksigner..."
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$APK_FINAL" \
  "$APK_ALIGNED"

echo "Verifying APK..."
"$BUILD_TOOLS/apksigner" verify --verbose "$APK_FINAL" | head -n 10
echo "---"
"$BUILD_TOOLS/aapt2" dump badging "$APK_FINAL" | grep -E "package:|sdkVersion:|targetSdkVersion:|application-label:|uses-permission:|launchable-activity:"
echo "---"
ls -lh "$APK_FINAL"
sha256sum "$APK_FINAL"
echo "BUILD SUCCESS: $APK_FINAL"
