#!/bin/bash
# Tests the code, builds module/login.dex from src/ and packs dist/guest-wifi-login.zip.
# module/ is the finished module. Shevery can install it straight from the repository.
# Needs a JDK (17 or later) and the Android SDK. Downloads nothing.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
JAR="$SDK/platforms/android-36/android.jar"
JDK="${JAVA17_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export JAVA_HOME="$JDK"

rm -rf build; mkdir -p build/test build/classes build/dex dist
"$JDK/bin/javac" -Xlint:all --release 17 --add-modules jdk.httpserver -d build/test src/guestlogin/Portal.java src/guestlogin/Rules.java tests/PortalTest.java
"$JDK/bin/java" -cp build/test guestlogin.PortalTest

"$JDK/bin/javac" -Xlint:all,-options --release 17 -cp "$JAR" -d build/classes src/guestlogin/*.java
"$SDK/build-tools/36.0.0/d8" --release --min-api 31 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')

cp build/dex/classes.dex module/login.dex
for f in module/*.sh; do sh -n "$f"; done
rm -f dist/guest-wifi-login.zip
(cd module && zip -qXr ../dist/guest-wifi-login.zip . -x '.*')
unzip -l dist/guest-wifi-login.zip
