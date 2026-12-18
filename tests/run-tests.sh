#!/bin/bash
# WeekendLogic の JVM テスト (Android SDK 不要、JDK のみ)
set -e
cd "$(dirname "$0")/.."
TC="${ANDROID_TOOLCHAIN:-$HOME/workspace/android-toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TC/jdk}"
PATH="$JAVA_HOME/bin:$PATH"
OUT=tests/build; rm -rf "$OUT"; mkdir -p "$OUT"
javac -encoding UTF-8 -d "$OUT" app/src/main/java/io/github/khys/weekendexchange/WeekendLogic.java tests/WeekendLogicTest.java
java -cp "$OUT" WeekendLogicTest
