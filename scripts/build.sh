#!/usr/bin/env bash
# Builds the APK.
#   bash scripts/build.sh            -> dist/lanframe-debug.apk
#   bash scripts/build.sh release    -> dist/lanframe-<version>.apk (signed with keystore.properties)
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android}"
GRADLE_VERSION=8.7

if [ ! -f gradlew ]; then
  if [ ! -x "$HOME/gradle/gradle-$GRADLE_VERSION/bin/gradle" ]; then
    echo "Downloading Gradle $GRADLE_VERSION..."
    mkdir -p "$HOME/gradle"
    wget -q "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" -O /tmp/gradle.zip
    unzip -q /tmp/gradle.zip -d "$HOME/gradle" && rm /tmp/gradle.zip
  fi
  "$HOME/gradle/gradle-$GRADLE_VERSION/bin/gradle" wrapper --gradle-version "$GRADLE_VERSION"
fi
chmod +x gradlew
mkdir -p dist

if [ "${1:-}" = "release" ]; then
  shift
  [ -f keystore.properties ] || echo "WARNING: keystore.properties missing - release APK will be signed with the DEBUG key"
  ./gradlew --no-daemon assembleRelease "$@"
  VERSION=$(grep -m1 "versionName" app/build.gradle | sed "s/.*'\(.*\)'.*/\1/")
  cp app/build/outputs/apk/release/app-release.apk "dist/lanframe-$VERSION.apk"
  echo "APK: $(pwd)/dist/lanframe-$VERSION.apk"
else
  ./gradlew --no-daemon assembleDebug "$@"
  cp app/build/outputs/apk/debug/app-debug.apk dist/lanframe-debug.apk
  echo "APK: $(pwd)/dist/lanframe-debug.apk"
fi
