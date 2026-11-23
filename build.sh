#!/bin/bash
# Builds TinyPlayer.apk. The toolchain (Gradle + Android SDK, ~1 GB) lives in $TOOLS (default /tmp/tinyplayer-tools), not in the project.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
TOOLS=${TOOLS:-/tmp/tinyplayer-tools}
SDK=$TOOLS/android-sdk
export ANDROID_HOME=$SDK ANDROID_SDK_ROOT=$SDK ANDROID_USER_HOME=$TOOLS/.android GRADLE_USER_HOME=$TOOLS/.gradle
mkdir -p $TOOLS
[ -x $TOOLS/gradle-7.6/bin/gradle ] || { curl -fL -o $TOOLS/g.zip https://services.gradle.org/distributions/gradle-7.6-bin.zip && unzip -q -o $TOOLS/g.zip -d $TOOLS && rm $TOOLS/g.zip; }
if [ ! -x $SDK/cmdline-tools/latest/bin/sdkmanager ]; then
  mkdir -p $SDK/cmdline-tools
  curl -fL -o $TOOLS/c.zip https://dl.google.com/android/repository/commandlinetools-linux-7583922_latest.zip
  unzip -q -o $TOOLS/c.zip -d $SDK/cmdline-tools && rm -rf $SDK/cmdline-tools/latest && mv $SDK/cmdline-tools/cmdline-tools $SDK/cmdline-tools/latest && rm $TOOLS/c.zip
fi
if [ ! -f $SDK/.pk ]; then
  yes | $SDK/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK --licenses >/dev/null 2>&1 || true
  $SDK/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK "platforms;android-34" "build-tools;34.0.0"
  touch $SDK/.pk
fi
echo "sdk.dir=$SDK" > $HERE/local.properties
cd $HERE
BUILD=${BUILD:-assembleDebug}
$TOOLS/gradle-7.6/bin/gradle --no-daemon -q $BUILD
cp app/build/outputs/apk/debug/app-debug.apk TinyPlayer.apk
ls -l TinyPlayer.apk
