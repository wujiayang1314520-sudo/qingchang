#!/bin/bash
set -e
cd "$(dirname "$0")"
AAPT2=aapt2
AAPT=aapt
D8=/tmp/bt34/android-14/d8
AJAR=/tmp/p35/android-35/android.jar
AJAR_PKG=/usr/lib/android-sdk/platforms/android-23/android.jar

rm -rf build/gen build/classes build/*.dex build/*.apk
mkdir -p build/gen build/classes

# 资源 -> R.java（用 aapt1 绕开系统 aapt2 解析 API35 资源表失败的问题）
$AAPT package -f -m -J build/gen -M app/AndroidManifest.xml -S app/res -I "$AJAR_PKG" 2>&1 | head -5

# java -> class
JOUT=$(javac -source 8 -target 8 -nowarn -bootclasspath "$AJAR" -d build/classes \
  build/gen/com/dafayu/qingchang/R.java \
  $(find app/src -name '*.java') 2>&1 || true)
if echo "$JOUT" | grep -q "error:"; then
  echo "$JOUT" | grep "error:" | head -10
  echo "BUILD FAILED (javac)"
  exit 1
fi

# class -> dex
$D8 --min-api 26 --lib "$AJAR" --output build/ $(find build/classes -name '*.class') 2>&1 | head -5

# 打包 + 塞 dex + 对齐 + 签名
$AAPT package -f -M app/AndroidManifest.xml -S app/res -I "$AJAR_PKG" -F build/unsigned.apk 2>&1 | head -5
cd build
zip -q -j unsigned.apk classes.dex
mkdir -p lib/arm64-v8a
cp ../app/libs/arm64-v8a/libadbexec.so lib/arm64-v8a/
zip -q unsigned.apk lib/arm64-v8a/libadbexec.so
cd ..
zipalign -f 4 build/unsigned.apk build/aligned.apk
# 签名口令通过环境变量传入，避免写进仓库
: "${QC_KS_PASS:?请先设置 QC_KS_PASS 环境变量}"
apksigner sign --ks qingchang.jks --ks-pass "pass:$QC_KS_PASS" \
  --key-pass "pass:$QC_KS_PASS" --ks-key-alias qingchang \
  --out build/qingchang.apk build/aligned.apk

echo "OK: build/qingchang.apk"
ls -l build/qingchang.apk
