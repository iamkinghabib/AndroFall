#!/bin/bash
# Build Androfall for Android with plain javac + Android build-tools (no Gradle).
# Requires: JDK 17 (JAVA_HOME) and Android SDK (ANDROID_HOME) with
# build-tools 35.0.0 and platform android-35 installed.
#
# On-device speech (Vosk, Apache-2.0) is bundled into the APK: the
# vosk-android + JNA libraries and the en-us-0.22-lgraph English model are fetched
# once into libs/ + assets/ (pinned URLs + SHA-256 below, git-ignored)
# and packaged in. The resulting APK is large by design — instant
# offline transcripts beat a small download.
#
# Signing: if release.keystore exists next to this script it is used (keep it
# private, never commit it — .gitignore already excludes it). Otherwise a new
# throwaway keystore is generated, which is fine for trying the app but means
# updates signed with a different key will not install over it.
set -e
cd "$(dirname "$0")"
if [ -z "$JAVA_HOME" ] || [ -z "$ANDROID_HOME" ]; then
  echo "Set JAVA_HOME (JDK 17) and ANDROID_HOME (Android SDK) first." >&2
  exit 1
fi
export PATH="$JAVA_HOME/bin:$PATH"
BT="$ANDROID_HOME/build-tools/35.0.0"
AJ="$ANDROID_HOME/platforms/android-35/android.jar"
OUT=build
VERSION_CODE=13
VERSION_NAME=0.0.13
# Clean compile outputs: stale classes from old package names were
# being dexed into the APK (found in 0.0.12 crash audit).
rm -rf "$OUT/classes" "$OUT/dex" "$OUT/gen"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen" libs

fetch() { # url file sha256
  if [ ! -f "$2" ]; then
    echo "Fetching $2 …"
    curl -fsSL --retry 3 -o "$2" "$1"
  fi
  echo "$3  $2" | sha256sum -c - >/dev/null || {
    echo "Checksum mismatch for $2 — delete it and rebuild." >&2; exit 1; }
}
fetch "https://repo1.maven.org/maven2/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar" \
  libs/vosk-android.aar e3b82bb877753569f5e5f007807e4bc6165c34ba04e772d1df93552af0d27ffa
fetch "https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar" \
  libs/jna.aar 3a03daf5a7212201c3a9b44f734dfc9babb3addcb5cbfa639f9f535e887925c0
fetch "https://alphacephei.com/vosk/models/vosk-model-en-us-0.22-lgraph.zip" \
  libs/vosk-model-en-us-0.22-lgraph.zip d9838b4aaa82a75c4a17f5aca300eaca129aaab2a7cbf951bafbb500eb9c4334

if [ ! -f libs/vosk-classes.jar ] || [ ! -f libs/jna-classes.jar ]; then
  (cd libs && unzip -qo vosk-android.aar classes.jar 'jni/*' && mv classes.jar vosk-classes.jar)
  (cd libs && unzip -qo jna.aar classes.jar 'jni/*' && mv classes.jar jna-classes.jar)
fi
if [ ! -f assets/model-en/.lgraph-0.22 ]; then
  # Larger lgraph model (better accent accuracy, grammar-capable).
  # Replace any older small model wholesale so no stale files remain.
  rm -rf assets/model-en libs/vosk-model-en-us-0.22-lgraph
  mkdir -p assets
  (cd libs && unzip -qo vosk-model-en-us-0.22-lgraph.zip)
  mv libs/vosk-model-en-us-0.22-lgraph assets/model-en
  # Vosk's Android unpacker expects a uuid file in the model dir.
  echo "freefall-model-en-0.22-lgraph" > assets/model-en/uuid
  touch assets/model-en/.lgraph-0.22
fi

KEYSTORE="${KEYSTORE:-release.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -alias freefall -keyalg RSA \
    -keysize 2048 -validity 10000 -storepass freefall -keypass freefall \
    -dname "CN=Androfall"
fi
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJ" --manifest AndroidManifest.xml \
  -A assets "$OUT/res.zip" --min-sdk-version 30 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --java "$OUT/gen"
javac -encoding UTF-8 -source 8 -target 8 \
  -cp "$AJ:libs/vosk-classes.jar:libs/jna-classes.jar" -d "$OUT/classes" \
  src/com/iamkinghabib/androfall/*.java $(find "$OUT/gen" -name '*.java')
"$BT/d8" --min-api 30 --lib "$AJ" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') libs/vosk-classes.jar libs/jna-classes.jar
(cd "$OUT/dex" && zip -q ../unsigned.apk classes*.dex)
# Native speech libraries, per ABI.
for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "$OUT/lib/$abi"
  cp "libs/jni/$abi/libvosk.so" "$OUT/lib/$abi/" 2>/dev/null || true
  cp "libs/jni/$abi/libjnidispatch.so" "$OUT/lib/$abi/" 2>/dev/null || true
done
(cd "$OUT" && zip -qr unsigned.apk lib)
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias freefall \
  --ks-pass pass:freefall --key-pass pass:freefall \
  --out "$OUT/Androfall-$VERSION_NAME.apk" "$OUT/aligned.apk"
echo "Built $OUT/Androfall-$VERSION_NAME.apk"
