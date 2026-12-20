#!/usr/bin/env bash
# Build manual ApexDM di VM ini (Gradle tidak bisa jalan: Java TCP diblokir
# sandbox). Di komputer biasa pakai proyek Gradle (./gradlew assembleRelease).
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
KOTLINC="${KOTLINC:-$HOME/workspace/tools/kotlinc/bin/kotlinc}"
STDLIB="${KOTLIN_STDLIB:-tools/kotlin-stdlib.jar}"
export JAVA_OPTS="${JAVA_OPTS:--Xmx512m}"
export KOTLIN_OPTS="${KOTLIN_OPTS:--Xmx1536m}"

for f in "$PLATFORM" "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$KOTLINC" "$STDLIB"; do
    [ -e "$f" ] || { echo "Tidak ditemukan: $f" >&2; exit 1; }
done

# Verifikasi checksum dependensi yang dipin.
if [ -f deps.lock ]; then
    while read -r sha path; do
        [ -z "$sha" ] && continue
        case "$sha" in \#*) continue;; esac
        actual=$(sha256sum "$path" | cut -d' ' -f1)
        if [ "$actual" != "$sha" ]; then
            echo "Checksum tidak cocok: $path" >&2; exit 1
        fi
    done < deps.lock
fi

rm -rf build
mkdir -p build/gen build/classes build/dex

echo "== aapt2 compile+link =="
"$BT/aapt2" compile --dir app/src/main/res -o build/res.zip
"$BT/aapt2" link \
    -o build/unsigned.apk \
    -I "$PLATFORM" \
    --manifest app/src/main/AndroidManifest.xml \
    --java build/gen \
    --min-sdk-version 29 \
    --target-sdk-version 34 \
    --version-code 6 \
    --version-name 1.2.1 \
    -A app/src/main/assets \
    build/res.zip

echo "== kotlinc =="
find app/src/main/java build/gen -name '*.kt' -o -name '*.java' > build/sources.txt
"$KOTLINC" @"build/sources.txt" \
    -classpath "$PLATFORM:$STDLIB" \
    -jvm-target 17 \
    -no-stdlib -no-reflect \
    -d build/classes

echo "== d8 =="
"$BT/d8" --release --min-api 29 \
    --lib "$PLATFORM" \
    --output build/dex \
    $(find build/classes -name '*.class') "$STDLIB"

echo "== kemas + zipalign + sign =="
cd build
cp unsigned.apk with-dex.apk
zip -q with-dex.apk -j dex/classes.dex
"$BT/zipalign" -f -p 4 with-dex.apk aligned.apk
cd ..

KEYSTORE=apexdm-release.keystore
PASS_FILE=keystore-password.txt
if [ ! -f "$KEYSTORE" ]; then
    if [ ! -f "$PASS_FILE" ]; then
        head -c 24 /dev/urandom | base64 | tr -d '\n' > "$PASS_FILE"
        chmod 600 "$PASS_FILE"
    fi
    keytool -genkeypair -keystore "$KEYSTORE" -alias apexdm \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=ApexDM, O=ApexDM, C=ID" \
        -storepass "$(cat "$PASS_FILE")" -keypass "$(cat "$PASS_FILE")"
fi

"$BT/apksigner" sign \
    --ks "$KEYSTORE" --ks-key-alias apexdm \
    --ks-pass "pass:$(cat "$PASS_FILE")" \
    --key-pass "pass:$(cat "$PASS_FILE")" \
    --out ApexDM-v1.2.1.apk build/aligned.apk

"$BT/apksigner" verify --verbose ApexDM-v1.2.1.apk
"$BT/zipalign" -c -p 4 ApexDM-v1.2.1.apk
ls -l ApexDM-v1.2.1.apk
sha256sum ApexDM-v1.2.1.apk
