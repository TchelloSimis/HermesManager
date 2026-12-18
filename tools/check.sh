#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME}" "${ANDROID_HOME:?Set ANDROID_HOME}"
export PATH="$JAVA_HOME/bin:$PATH"
export TZ=UTC
python3 -IB tools/bundle.py
python3 -B -m unittest discover -s bridge -v
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
bt=$ANDROID_HOME/build-tools/36.0.0
platform=$ANDROID_HOME/platforms/android-36/android.jar
"$bt/aapt2" compile --dir android/res -o "$work/res.zip"
"$bt/aapt2" link -I "$platform" --manifest android/AndroidManifest.xml --java "$work" -o "$work/res.apk" "$work/res.zip"
unzip -p "${PACE_DEPS:-$HOME/.cache/pace-android/1.32.0}/ort.aar" classes.jar > "$work/ort.jar"
cp="$platform:$work/ort.jar"
javac -J-XX:ActiveProcessorCount=2 --release 11 -encoding UTF-8 -proc:none -cp "$cp" -d "$work/classes" "$work/br/com/tchello/pace/R.java" android/src/*.java tests/{activity,forecast}/*.java
for test in CounterTest ColdStartV2 EarlyTest ProjectionTest ScaleTest; do
    java -Xmx128m -XX:ActiveProcessorCount=2 -cp "$work/classes" "br.com.tchello.pace.$test"
done
java -cp "$work/classes:$cp" br.com.tchello.pace.Queries | python3 -B tests/activity/test_sql.py -v
