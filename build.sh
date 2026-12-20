#!/usr/bin/env bash
set -euo pipefail
ROOT="C:/Users/PC2/WorkBuddy/2026-11-23-19-51-06"
PROJ="$ROOT/replica4"
TOOLS="$ROOT/tools"
SDK="C:/Users/PC2/android-build/android-sdk"
BT="$SDK/build-tools/34.0.0"
JRE="$TOOLS/jdk-21.0.13.1+2-jre/bin"
export JAVA_HOME="C:/Users/PC2/WorkBuddy/2026-11-23-19-51-06/tools/jdk-21.0.13.1+2-jre"
export PATH="$JRE:$PATH"

echo "[1/7] 编译资源"
rm -f "$PROJ/compiled.zip" "$PROJ/base.apk" "$PROJ/aligned.apk" "$PROJ/pandamp.apk" "$PROJ/classes.dex"; find "$PROJ/classes" -name '*.class' -delete 2>/dev/null || true; find "$PROJ/gen" -name '*.java' -delete 2>/dev/null || true; mkdir -p "$PROJ/dexout" "$PROJ/gen" "$PROJ/classes"
"$BT/aapt2.exe" compile --dir "$PROJ/res" -o "$PROJ/compiled.zip"

echo "[2/7] 链接资源与清单"
"$BT/aapt2.exe" link -o "$PROJ/base.apk" \
  -I "$SDK/platforms/android-34/android.jar" \
  --manifest "$PROJ/AndroidManifest.xml" \
  --java "$PROJ/gen" \
  --min-sdk-version 23 --target-sdk-version 34 \
  "$PROJ/compiled.zip"

echo "[3/7] 编译 Java"
"$JRE/java.exe" -jar "$TOOLS/ecj.jar" -source 8 -target 8 \
  -bootclasspath "$SDK/platforms/android-34/android.jar" \
  -cp "$PROJ/gen" -d "$PROJ/classes" \
  "$PROJ/src/com/pandamp/music/MainActivity.java" \
  "$PROJ/src/com/pandamp/music/AudioSpectrum.java" \
  "$PROJ/src/com/pandamp/music/CircleCoverView.java" \
  "$PROJ/src/com/pandamp/music/LyricView.java" \
  "$PROJ/src/com/pandamp/music/PlaylistDrawer.java" \
  "$PROJ/src/com/pandamp/music/LibraryStore.java" \
  "$PROJ/src/com/pandamp/music/LibraryData.java" \
  "$PROJ/src/com/pandamp/music/MediaLibraryView.java" \
  "$PROJ/src/com/pandamp/music/TreeSongScanner.java" \
  "$PROJ/src/com/pandamp/music/LunarCalendar.java"

echo "[4/7] 生成 DEX"
find "$PROJ/classes" -name '*.class' > "$PROJ/classlist.txt"
"$JRE/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$SDK/platforms/android-34/android.jar" \
  --min-api 23 --output "$PROJ/dexout" @"$PROJ/classlist.txt"
cp "$PROJ/dexout/classes.dex" "$PROJ/classes.dex"

echo "[5/7] 打包 DEX 进 APK"
"/c/Users/PC2/.workbuddy/binaries/python/versions/3.13.12/python" - <<'PY'
import zipfile, os
base = r"C:\Users\PC2\WorkBuddy\2026-11-23-19-51-06\replica4"
with zipfile.ZipFile(os.path.join(base, 'base.apk'), 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(os.path.join(base, 'classes.dex'), 'classes.dex')
print('classes.dex added')
PY

echo "[6/7] 对齐"
"$BT/zipalign.exe" -f 4 "$PROJ/base.apk" "$PROJ/aligned.apk"

echo "[7/7] 签名"
if [ ! -f "$PROJ/debug.jks" ]; then
  "$JRE/keytool.exe" -genkeypair -keystore "$PROJ/debug.jks" -storepass android -keypass android \
    -alias replica -dname "CN=XSTV Music Replica" -validity 10000 -keyalg RSA >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks "$PROJ/debug.jks" --ks-pass pass:android --key-pass pass:android \
  --out "$PROJ/pandamp.apk" "$PROJ/aligned.apk"
"$BT/apksigner.bat" verify --print-certs "$PROJ/pandamp.apk" | head -5
ls -lh "$PROJ/pandamp.apk"
