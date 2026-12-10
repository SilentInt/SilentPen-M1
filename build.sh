#!/usr/bin/env bash
# SilentPen-M1 构建脚本：aapt2 + javac + d8 + zipalign + apksigner
# 基于 SilentPenOverlay/build.sh，路径改为本机 Linux 工具链。
set -e

DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/mnt/c/tools/android-sdk}}"
BT="${BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
AJ="${ANDROID_JAR:-$SDK/platforms/android-34/android.jar}"

if [ ! -d "$BT" ]; then
  echo "!! 找不到 build-tools: $BT"; exit 1
fi
if [ ! -f "$AJ" ]; then
  echo "!! 找不到 android.jar: $AJ"; exit 1
fi

echo "SDK : $SDK"
echo "BT  : $BT"
echo "JAR : $AJ"

OUT="$DIR/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "==> javac"
find "$DIR/src" -name "*.java" > "$OUT/sources.txt"
javac -source 8 -target 8 -encoding UTF-8 -nowarn \
      -classpath "$AJ" \
      -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> d8"
find "$OUT/classes" -name "*.class" > "$OUT/classes.txt"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
     --min-api 25 --lib "$AJ" --output "$OUT/dex" @"$OUT/classes.txt"

echo "==> aapt2 link"
aapt2 link -o "$OUT/base.apk" -I "$AJ" \
     --manifest "$DIR/AndroidManifest.xml" \
     --min-sdk-version 25 --target-sdk-version 27

echo "==> 打包 dex"
python3 -I - "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unsigned.apk" <<'PY'
import sys, zipfile, shutil
src, dex, dst = sys.argv[1:4]
shutil.copyfile(src, dst)
with zipfile.ZipFile(dst, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
PY

echo "==> 对齐"
zipalign -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KS="$DIR/keystore.jks"
if [ ! -f "$KS" ]; then
  echo "==> 生成签名密钥（仅本地）"
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
          -alias pen -keyalg RSA -keysize 2048 -validity 10000 \
          -dname "CN=SilentPen-M1, O=SilentInt, C=CN" >/dev/null 2>&1
fi

echo "==> 签名"
apksigner sign --ks "$KS" --ks-pass pass:android \
     --key-pass pass:android --out "$DIR/SilentPen-M1.apk" "$OUT/aligned.apk"

apksigner verify "$DIR/SilentPen-M1.apk"
echo "==> 完成: $DIR/SilentPen-M1.apk"
