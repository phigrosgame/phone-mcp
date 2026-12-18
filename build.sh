#!/usr/bin/env bash
# Builds app-debug.apk without Android Studio or Gradle.
#
# Needs: JDK (javac, keytool), and Debian/Ubuntu packages: aapt zipalign apksigner dalvik-exchange
#   sudo apt-get install aapt zipalign apksigner dalvik-exchange
# The Android API classes come from Robolectric's android-all jar on Maven Central
# (API 34 framework, used only to compile against; nothing from it goes into the APK).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/app/src/main"
CACHE="${PHONE_MCP_CACHE:-$HOME/.cache/phone-mcp}"
OUT="$HERE/build"
ANDROID_ALL_VER="14-robolectric-10818077"
VERSION_CODE="$(grep -o 'versionCode = [0-9]*' "$HERE/app/build.gradle.kts" | grep -o '[0-9]*$')"
VERSION_NAME="$(grep -o 'versionName = "[^"]*"' "$HERE/app/build.gradle.kts" | sed 's/.*"\(.*\)"/\1/')"
ANDROID_JAR="$CACHE/android-all-$ANDROID_ALL_VER.jar"
BT="$(ls -d /usr/lib/android-sdk/build-tools/* | head -n1)"

mkdir -p "$CACHE"
if [ ! -f "$ANDROID_JAR" ]; then
  echo "Downloading Android API jar ($ANDROID_ALL_VER, ~130 MB)..."
  curl -fL -o "$ANDROID_JAR.part" \
    "https://repo.maven.apache.org/maven2/org/robolectric/android-all/$ANDROID_ALL_VER/android-all-$ANDROID_ALL_VER.jar"
  mv "$ANDROID_JAR.part" "$ANDROID_JAR"
fi

# ONNX Runtime 1.19.2 (Android AAR from Maven Central; last version whose classes are Java 8 bytecode, which dx needs)
ORT_VER="1.19.2"
ORT_AAR="$CACHE/onnxruntime-android-$ORT_VER.aar"
if [ ! -f "$ORT_AAR" ]; then
  echo "Downloading ONNX Runtime $ORT_VER (~28 MB)..."
  curl -fL -o "$ORT_AAR.part" \
    "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/$ORT_VER/onnxruntime-android-$ORT_VER.aar"
  mv "$ORT_AAR.part" "$ORT_AAR"
fi

# Shizuku 13.1.5 AIDL interfaces only (Apache-2.0, Maven Central). The api/provider jars use
# lambdas that dx can't convert (the app crashed with NoSuchMethodError metafactory), so the
# client side is our own MiniShizuku + ShizukuProviderLite.
SHZ_VER="13.1.5"
SHZ_JARS=""
for a in aidl; do
  f="$CACHE/shizuku-$a-$SHZ_VER.aar"
  if [ ! -f "$f" ]; then
    curl -fL -o "$f.part" "https://repo.maven.apache.org/maven2/dev/rikka/shizuku/$a/$SHZ_VER/$a-$SHZ_VER.aar"
    mv "$f.part" "$f"
  fi
done

# PaddleOCR PP-OCRv4 models (Apache-2.0), taken from the rapidocr_onnxruntime wheel on PyPI
MODELS="$SRC/assets/ocr"
if [ ! -f "$MODELS/det.onnx" ] || [ ! -f "$MODELS/rec.onnx" ]; then
  echo "Downloading OCR models (~15 MB)..."
  TMPW="$(mktemp -d)"
  python3 -m pip download --no-deps --only-binary=:all: --python-version 3.11 rapidocr_onnxruntime==1.4.4 -d "$TMPW" >/dev/null
  mkdir -p "$MODELS"
  unzip -o -j -q "$TMPW"/rapidocr_onnxruntime-1.4.4-py3-none-any.whl \
    rapidocr_onnxruntime/models/ch_PP-OCRv4_det_infer.onnx rapidocr_onnxruntime/models/ch_PP-OCRv4_rec_infer.onnx -d "$TMPW/m"
  mv "$TMPW/m/ch_PP-OCRv4_det_infer.onnx" "$MODELS/det.onnx"
  mv "$TMPW/m/ch_PP-OCRv4_rec_infer.onnx" "$MODELS/rec.onnx"
  rm -rf "$TMPW"
fi

rm -rf "$OUT"
mkdir -p "$OUT"/{res,gen,classes,dex,ort,apkroot/lib/arm64-v8a}
unzip -q -o "$ORT_AAR" classes.jar 'jni/arm64-v8a/*' -d "$OUT/ort"
cp "$OUT/ort/jni/arm64-v8a/"*.so "$OUT/apkroot/lib/arm64-v8a/"
# Route planner (MaaEnd navmesh, see native/navplan/README.md), a static arm64 program named .so
cp "$HERE/native/libnavplan.so" "$OUT/apkroot/lib/arm64-v8a/libnavplan.so"
chmod 755 "$OUT/apkroot/lib/arm64-v8a/libnavplan.so"
# Fixed file times so unchanged files are byte-identical between builds (small patches).
touch -t 198001010000 "$OUT/apkroot/lib/arm64-v8a/"*.so "$OUT/apkroot/lib/arm64-v8a" "$OUT/apkroot/lib" "$OUT/apkroot"
for a in aidl; do
  mkdir -p "$OUT/shz/$a"
  unzip -q -o "$CACHE/shizuku-$a-$SHZ_VER.aar" classes.jar -d "$OUT/shz/$a"
  SHZ_JARS="$SHZ_JARS:$OUT/shz/$a/classes.jar"
done

echo "1/5 resources"
# The manifest has no package attribute (Gradle sets it from "namespace"), so add it here.
sed 's|<manifest |<manifest package="com.phonemcp" |' "$SRC/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -A "$SRC/assets" "$OUT/res/res.zip"

echo "2/5 java"
find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -nowarn -Xlint:-options --release 8 -encoding UTF-8 \
  -classpath "$ANDROID_JAR:$OUT/ort/classes.jar$SHZ_JARS" -d "$OUT/classes" @"$OUT/sources.txt"

echo "3/5 dex"
"$BT/dx" --dex --min-sdk-version=26 --output="$OUT/dex/classes.dex" "$OUT/classes" "$OUT/ort/classes.jar" $(echo "$SHZ_JARS" | tr ':' ' ')

echo "4/5 package"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
touch -t 198001010000 "$OUT/dex/classes.dex"
(cd "$OUT/dex" && zip -q -X "$OUT/unaligned.apk" classes.dex)
(cd "$OUT/apkroot" && zip -q -X -r "$OUT/unaligned.apk" lib)
"$BT/zipalign" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

echo "5/5 sign"
KS="$HERE/debug.keystore"
RK="$HERE/release-key"   # 主人的新金鑰（6.17 起）：key.pk8 + cert.pem + lineage（舊→新輪替紀錄）。不上傳存取庫。
OLD_SIGNER="--ks $KS --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey"
if [ -f "$RK/key.pk8" ] && [ -f "$RK/cert.pem" ] && [ -f "$RK/lineage" ]; then
  if [ -f "$KS" ]; then
    # 舊金鑰簽 v1/v2，新金鑰簽 v3 並附輪替紀錄：已裝舊版的手機照常更新，之後只認新金鑰
    "$BT/apksigner" sign --v4-signing-enabled false $OLD_SIGNER \
      --next-signer --key "$RK/key.pk8" --cert "$RK/cert.pem" \
      --lineage "$RK/lineage" --out "$HERE/phone-mcp.apk" "$OUT/aligned.apk"
  else
    # 沒有舊金鑰也能簽：只用新金鑰，靠 lineage 讓 Android 9 以上的手機接受
    "$BT/apksigner" sign --v1-signing-enabled false --v2-signing-enabled false --v4-signing-enabled false --key "$RK/key.pk8" --cert "$RK/cert.pem" \
      --lineage "$RK/lineage" --out "$HERE/phone-mcp.apk" "$OUT/aligned.apk"
  fi
else
  if [ ! -f "$KS" ] && [ "${NEW_KEY:-}" != "1" ]; then
    echo "找不到簽章金鑰：需要 release-key/（key.pk8、cert.pem、lineage，向主人要）或舊的 debug.keystore。" >&2
    echo "換一把全新金鑰，手機會裝不上（只能解除安裝重裝）；確定要才用 NEW_KEY=1 bash build.sh。" >&2
    exit 1
  fi
  if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Phone MCP Debug,O=Android,C=US" >/dev/null 2>&1
  fi
  "$BT/apksigner" sign --v4-signing-enabled false $OLD_SIGNER --out "$HERE/phone-mcp.apk" "$OUT/aligned.apk"
fi
"$BT/apksigner" verify "$HERE/phone-mcp.apk"
echo "Built: $HERE/phone-mcp.apk"
