#!/usr/bin/env bash
# Builds the APK without the Android SDK or Gradle.
# Needs: aapt2, zipalign, apksigner, java, and these paths in the environment:
#   ANDROID_JAR  framework jar with resources (Robolectric's android-all, or an SDK android.jar)
#   ANDROID_RES_JAR  optional older framework for aapt2 releases that cannot read ANDROID_JAR
#   KOTLIN_HOME  unpacked kotlin-compiler release
#   R8_JAR       r8lib.jar
# It signs with debug.keystore in the project folder, which is not in the repo (see README.md).
set -euo pipefail
cd "$(dirname "$0")/.."
SRC=app/src/main
OUT=build/manual
JDK=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
VERSION_CODE=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
VERSION_NAME=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/dex"
sed 's/<manifest /<manifest package="app.lcars.launcher" /' $SRC/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
aapt2 compile --dir $SRC/res -o "$OUT/res.zip"
aapt2 link -I "${ANDROID_RES_JAR:-$ANDROID_JAR}" --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" --proguard "$OUT/aapt.pro" \
  --min-sdk-version 26 --target-sdk-version 35 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -o "$OUT/base.apk" "$OUT/res.zip"
javac -nowarn --release 17 -d "$OUT/classes" $(find "$OUT/gen" -name '*.java')
"$KOTLIN_HOME/bin/kotlinc" -jvm-target 17 -no-reflect -cp "$ANDROID_JAR:$OUT/classes" -d "$OUT/classes" $(find $SRC/kotlin -name '*.kt')
(cd "$OUT/classes" && jar cf ../classes.jar .)
java -cp "$R8_JAR" com.android.tools.r8.R8 --release --min-api 26 --lib "$ANDROID_JAR" --lib "$JDK" \
  --pg-conf "$OUT/aapt.pro" --pg-conf app/proguard-rules.pro --output "$OUT/dex" \
  "$OUT/classes.jar" "$KOTLIN_HOME/lib/kotlin-stdlib.jar"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
(cd "$OUT/dex" && zip -q ../unaligned.apk classes*.dex)
zipalign -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"
apksigner sign --ks debug.keystore --ks-pass pass:android --min-sdk-version 26 --out "$OUT/lcars-launcher-$VERSION_NAME.apk" "$OUT/aligned.apk"
ls -l "$OUT"/lcars-launcher-*.apk
