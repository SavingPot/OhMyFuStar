#!/usr/bin/env bash
# Build the OhMyFuStar Android app (debug APK) with the local toolchain.
# Usage: tools/build_app.sh [--install]
set -euo pipefail
cd "$(dirname "$0")/.."

export JAVA_HOME="$PWD/tools/jdk"
export ANDROID_HOME="$PWD/tools/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$PATH"

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [ ! -d "$ANDROID_HOME/platforms/android-35" ]; then
  yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null 2>&1 || true
  yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" \
    'platform-tools' 'platforms;android-35' 'build-tools;35.0.0'
fi

echo "sdk.dir=$ANDROID_HOME" > local.properties

GRADLE="$PWD/tools/gradle-8.9/bin/gradle"
if [ ! -x "$GRADLE" ]; then
  echo "Gradle not found at $GRADLE" >&2
  exit 1
fi

"$GRADLE" --no-daemon --console=plain assembleDebug

mkdir -p out
cp app/build/outputs/apk/debug/app-debug.apk out/ohmyfustar-debug.apk
echo "APK: out/ohmyfustar-debug.apk"

if [ "${1:-}" = "--install" ]; then
  adb install -r out/ohmyfustar-debug.apk
  adb shell am start -n dev.ohmyfustar.app/.MainActivity
fi