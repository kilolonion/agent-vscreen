#!/bin/sh
set -eu
cd "$(dirname "$0")"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT HUP INT TERM
trace=src/main/java/com/kilon/avstorture/gestureprobe/TouchTrace.java
if [ -n "${ECJ_JAR:-}" ]; then
    java -jar "$ECJ_JAR" -21 -proc:none -d "$out" "$trace" jvm-test/TouchTraceCheck.java
else
    javac --release 21 -d "$out" "$trace" jvm-test/TouchTraceCheck.java
fi
java -cp "$out" com.kilon.avstorture.gestureprobe.TouchTraceCheck
