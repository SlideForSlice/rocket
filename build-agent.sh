#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

STUDIO="/Applications/Android Studio.app/Contents"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-$STUDIO/jbr/Contents/Home}"
KOTLIN="$STUDIO/plugins/Kotlin/kotlinc"
TOOLS="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
PLATFORM="$SDK/platforms/$(ls "$SDK/platforms" | sort -V | tail -1)/android.jar"
GSON=$(ls "$STUDIO"/lib/*gson*.jar | head -1)
STDLIB="$KOTLIN/lib/kotlin-stdlib.jar"
KEYSTORE="$HOME/.android/debug.keystore"
OUT=build
PROTOCOL=$(cksum < protocol/examples.jsonl | cut -d' ' -f1)

test_agent() {
  rm -rf $OUT/test
  bash "$KOTLIN/bin/kotlinc" agent/src/{Model,Matcher,Locators,Commands,Recorder,Requests}.kt agent/test/*.kt -cp "$GSON" -d $OUT/test
  "$JAVA_HOME/bin/java" -cp "$OUT/test:$STDLIB" dev.rocket.agent.AgentTestKt
  "$JAVA_HOME/bin/java" -cp "$OUT/test:$STDLIB:$GSON" dev.rocket.agent.ProtocolTestKt protocol/examples.jsonl
}

build_apk() {
  local app=$1 dir=$OUT/$1
  rm -rf "$dir"
  mkdir -p "$dir/dex"
  local sources=("$app"/src/*.kt)
  if [ "$app" = agent ]; then
    echo "package dev.rocket.agent; const val PROTOCOL = ${PROTOCOL}L" > "$dir/Protocol.kt"
    sources+=("$dir/Protocol.kt")
  fi
  bash "$KOTLIN/bin/kotlinc" "${sources[@]}" -cp "$PLATFORM" -no-reflect -jvm-target 1.8 -d "$dir/classes.jar"
  "$TOOLS/d8" --release --min-api 26 --lib "$PLATFORM" --output "$dir/dex" "$dir/classes.jar" "$STDLIB"
  "$TOOLS/aapt2" link --manifest "$app/AndroidManifest.xml" -I "$PLATFORM" -o "$dir/raw.apk"
  (cd "$dir/dex" && zip -q ../raw.apk classes.dex)
  "$TOOLS/zipalign" -f 4 "$dir/raw.apk" "$dir/aligned.apk"
  "$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --out "apk/rocket-$app.apk" "$dir/aligned.apk"
  "$TOOLS/apksigner" verify --min-sdk-version 26 "apk/rocket-$app.apk"
}

mkdir -p $OUT apk "$HOME/.android"
[ -f "$KEYSTORE" ] || "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
  -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000

test_agent
build_apk agent
build_apk demo
rm -f apk/*.idsig
ls -l apk
