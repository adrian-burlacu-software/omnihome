#!/usr/bin/env bash
# Run after the Android build has cached its Kotlin dependencies.
set -euo pipefail
cd "$(dirname "$0")"
main=../../../app/src/main
jdk="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
out=.build
mkdir -p "$out/headers/android"
touch "$out"/headers/android/{log,native_window,native_window_jni}.h
printf '#include "%s/memory-window.h"\n' "$PWD" > "$out/headers/android/native_window.h"
shader="$(realpath "$main/cpp/homewindow/embed_shader.cmake")"
(cd "$out" && cmake -P "$shader")
cc -DEGL_NO_PLATFORM_SPECIFIC_TYPES -D_GNU_SOURCE -fPIC -O2 -Wall -Werror -shared \
  -I"$jdk/include" -I"$jdk/include/linux" -I"$out/headers" \
  -I"$out" -I"$main/cpp/homewindow" "$main/cpp/homewindow/wlbridge.c" "$main/cpp/homewindow/apex_gl.c" -lEGL -lGLESv2 -lm -o "$out/libwlbridge.so"

compiler=("$cache"/org.jetbrains.kotlin/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime,kotlin-daemon-embeddable,kotlin-build-tools-api}/2.4.21/*/*.jar
    "$cache"/org.jetbrains.kotlin/kotlin-reflect/1.6.10/*/*.jar
    "$cache"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.8.0/*/*.jar
    "$cache"/org.jetbrains/annotations/*/*/*.jar)
cp="$(IFS=:; echo "${compiler[*]}")"
libs=("$cache"/org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/*.jar)
java -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -classpath "${libs[0]}:${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-37.2/android.jar" \
    -d "$out/test.jar" "$main"/kotlin/dev/omalauncher/wayland/*.kt ./*.kt
printf '%s\n' "${libs[0]}" > "$out/stdlib"
