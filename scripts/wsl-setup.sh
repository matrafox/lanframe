#!/usr/bin/env bash
# Prepares an Ubuntu (WSL or plain Linux) environment for building LanFrame:
# JDK 17, Android SDK (platform 34, build-tools 34), Gradle 8.7.
# Usage: bash scripts/wsl-setup.sh
set -euo pipefail

GRADLE_VERSION=8.7
CMDLINE_ZIP=commandlinetools-linux-11076708_latest.zip
export ANDROID_HOME="$HOME/android"

sudo apt update
sudo apt install -y openjdk-17-jdk-headless unzip wget

if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  cd "$ANDROID_HOME/cmdline-tools"
  wget -q "https://dl.google.com/android/repository/$CMDLINE_ZIP"
  unzip -q "$CMDLINE_ZIP" && rm "$CMDLINE_ZIP"
  mv cmdline-tools latest
fi

if ! grep -q ANDROID_HOME "$HOME/.bashrc"; then
  echo 'export ANDROID_HOME=$HOME/android' >> "$HOME/.bashrc"
  echo 'export PATH=$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools' >> "$HOME/.bashrc"
fi
export PATH="$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools"

yes | sdkmanager --licenses > /dev/null || true
sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"

if [ ! -x "$HOME/gradle/gradle-$GRADLE_VERSION/bin/gradle" ]; then
  mkdir -p "$HOME/gradle"
  wget -q "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" -O /tmp/gradle.zip
  unzip -q /tmp/gradle.zip -d "$HOME/gradle" && rm /tmp/gradle.zip
fi

# On WSL, use the Windows adb (it sees USB devices); on plain Linux, platform-tools adb is used.
if grep -qi microsoft /proc/version 2>/dev/null && [ -x /mnt/c/platform-tools/adb.exe ] \
    && ! grep -q "alias adb=" "$HOME/.bashrc"; then
  echo "alias adb='/mnt/c/platform-tools/adb.exe'" >> "$HOME/.bashrc"
fi

echo "Done. Build with: bash scripts/build.sh"
