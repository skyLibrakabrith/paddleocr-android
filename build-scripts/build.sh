#!/data/data/com.dshmobile.shell/files/usr/bin/bash
# ============================================================
#  PaddleOCR Android APK 构建脚本 (无需 Gradle / Android Studio)
#
#  依赖 (放到 WORK/ 目录下):
#    jbr21/         JetBrains Runtime 21 for Android arm64 (提供 java/javac)
#    ecj.jar        Eclipse JDT 编译器 (编译 Java 源码)
#    d8.jar         Android d8 (class -> dex)
#    apksigner.jar  APK 签名工具
#    android.jar    Android SDK 平台 jar (aapt2 需要)
#    aapt2          资源打包 (android arm64 二进制 + 依赖 .so)
#    apkbuild/lib/  llama.cpp 各 .so + libonnxruntime*.so
#    models/        量化后的 GGUF 模型
#
#  用法: bash build-scripts/build.sh [版本号]
# ============================================================
set -e
VER="${1:-28}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${WORK:-/data/data/com.dshmobile.shell/files/home/tmp/ocr-apk}"   # 工具链所在目录

cd "$ROOT"

# ---------- 1. 编译 Java -> class ----------
rm -rf app/build/classes && mkdir -p app/build/classes
JBR="$WORK/jbr21"
LD_LIBRARY_PATH="$JBR/lib:$JBR/lib/server" "$JBR/bin/java" -cp "$WORK/ecj.jar" \
  org.eclipse.jdt.internal.compiler.batch.Main -proc:none -1.8 \
  -cp "$WORK/sdk33/android-13/android.jar:$WORK/ort/classes.jar" \
  -d app/build/classes app/src/main/java/com/ocr/app/*.java

# ---------- 2. class -> dex (含 ORT 的 Java 类) ----------
rm -f app/build/classes.dex
LD_LIBRARY_PATH="$JBR/lib:$JBR/lib/server" "$JBR/bin/java" -Xmx1536m \
  -cp "$WORK/d8x/data/data/com.termux/files/usr/share/java/d8.jar" \
  com.android.tools.r8.D8 --lib "$WORK/sdk33/android-13/android.jar" \
  --min-api 24 --output app/build \
  app/build/classes/com/ocr/app/*.class "$WORK/ort/classes.jar"

# ---------- 3. 资源 link (生成 APK 容器) ----------
LD_LIBRARY_PATH="$WORK/tmuxlib" \
  "$WORK/aapt2x/data/data/com.termux/files/usr/bin/aapt2" link \
  -I "$WORK/sdk33/android-13/android.jar" \
  --manifest app/src/main/AndroidManifest.xml \
  -o "app/build/v${VER}-unsigned.apk"

# ---------- 4. 打入 dex + 各 native 库 ----------
node build-scripts/mkzip.js "app/build/v${VER}-unsigned.apk" "classes.dex=app/build/classes.dex"
node --max-old-space-size=1024 build-scripts/mkzip.js "app/build/v${VER}-unsigned.apk" \
  $(cat "$WORK/specs2.txt" 2>/dev/null || true)

# ---------- 5. 签名 ----------
LD_LIBRARY_PATH="$JBR/lib:$JBR/lib/server" "$JBR/bin/java" -Xmx1024m \
  -cp "$WORK/apksignerx/data/data/com.termux/files/usr/share/java/apksigner.jar" \
  com.android.apksigner.ApkSignerTool sign \
  --ks "$WORK/ocrkey.p12" --ks-pass pass:ocrpass123 \
  --ks-key-alias ocrkey --key-pass pass:ocrpass123 \
  --out "app/build/v${VER}-signed.apk" "app/build/v${VER}-unsigned.apk"

echo "✅ 生成 app/build/v${VER}-signed.apk"
