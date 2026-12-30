#!/usr/bin/env bash
# Build «ابعتها» (Ibaatha) without Gradle: aapt2 + javac + d8 + zipalign + apksigner.
# Pure Java + ZXing core 3.5.3 jar (Apache-2.0), fetched at build time
# by fetch-deps.sh from Maven Central (SHA-256 pinned; not stored in
# this text-only repository). minSdk 24, target 34.
# Signing key: ibaatha-release.p12 + signing.properties in this folder
# (kept OUT of the source zip; reuse for future versions so updates install
# over the previous version keeping history/settings).
set -euo pipefail
cd "$(dirname "$0")"
./fetch-deps.sh

if [ -z "${ANDROID_HOME:-}" ]; then
  for cand in "$HOME/Android/Sdk" "$HOME/workspace/android-toolchain/sdk" /opt/android-sdk; do
    if [ -d "$cand" ]; then ANDROID_HOME="$cand"; break; fi
  done
fi
for cand in "$HOME/.local/jdk" "$HOME/workspace/android-toolchain/jdk"; do
  if [ -x "$cand/bin/java" ]; then
    export JAVA_HOME="$cand"
    export PATH="$JAVA_HOME/bin:$PATH"
    break
  fi
done
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT="${1:-./Ibaatha.apk}"
VERSION_CODE="${VERSION_CODE:-2}"
VERSION_NAME="${VERSION_NAME:-1.1}"
ZXING="libs/zxing-core-3.5.3.jar"

mkdir -p build/classes build/gen build/dex "$(dirname "$OUT")"
rm -rf build/classes build/dex
mkdir -p build/classes build/dex

echo "==> Compiling resources"
"$BT/aapt2" compile --dir res -o build/res.zip

echo "==> Linking APK"
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --java build/gen \
  -A assets \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  build/res.zip

echo "==> Compiling Java"
find src build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 8 -target 8 \
  -classpath "$ANDROID_JAR:$ZXING" \
  -d build/classes @build/sources.txt
(cd build/classes && jar cf ../classes.jar .)

echo "==> Dexing"
"$BT/d8" --release --min-api 24 --lib "$ANDROID_JAR" \
  --output build/dex build/classes.jar "$ZXING"
ls -l build/dex

echo "==> Packaging dex"
python3 - <<'PY'
import zipfile, shutil, glob, os
shutil.copy('build/unsigned.apk', 'build/with-dex.apk')
with zipfile.ZipFile('build/with-dex.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    for dex in sorted(glob.glob('build/dex/classes*.dex')):
        z.write(dex, os.path.basename(dex))
PY

echo "==> Aligning"
"$BT/zipalign" -f 4 build/with-dex.apk build/aligned.apk

if [ ! -f signing.properties ]; then
  echo "==> Generating signing password (signing.properties, keep private)"
  python3 - <<'PY'
import secrets
with open('signing.properties', 'w') as f:
    f.write('storepass=' + secrets.token_urlsafe(24) + '\n')
    f.write('alias=ibaatha\n')
PY
  chmod 600 signing.properties
fi
STOREPASS=$(grep '^storepass=' signing.properties | cut -d= -f2-)
ALIAS=$(grep '^alias=' signing.properties | cut -d= -f2-)

if [ ! -f ibaatha-release.p12 ]; then
  echo "==> Generating release keystore"
  keytool -genkeypair -keystore ibaatha-release.p12 -storetype PKCS12 \
    -storepass "$STOREPASS" -keypass "$STOREPASS" -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Ibaatha,O=defha,C=YE"
  chmod 600 ibaatha-release.p12
fi

echo "==> Signing"
"$BT/apksigner" sign --ks ibaatha-release.p12 \
  --ks-pass "pass:$STOREPASS" --key-pass "pass:$STOREPASS" \
  --ks-key-alias "$ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$OUT" build/aligned.apk

"$BT/apksigner" verify --verbose "$OUT"
echo "APK ready: $OUT"
ls -lh "$OUT"
