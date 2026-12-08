#!/bin/bash
# build.sh <out dir>  -- package the app's AssetExtractor with ExtractBench, as a jar for the
# host JVM and a dex for a device, so the first-start extraction can be timed without an APK.
#
# Run a unit-test build first (./gradlew :app:testOmdroidDebugUnitTest): the extractor
# classes are taken from its output, so the bench always measures the tree as compiled.
#
#   out/extract-bench.jar       host:   java -cp "$(cat out/host.classpath)" ExtractBench extract rootfs.bin - /tmp/omdroid-extract-bench
#   out/extract-bench.dex       device: see run-device.sh
#   out/libzstd-jni.so          the arm64 decoder the dex loads
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../../../.." && pwd)
OUT=${1:?usage: build.sh <out dir>}
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
CACHE=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
# OMDROID_BENCH_CLASSES names another class tree, e.g. one saved from the build of an
# earlier commit, so the old and the new extractor can be timed side by side.
CLASSES=${OMDROID_BENCH_CLASSES:-$REPO/app/build/intermediates/built_in_kotlinc/omdroidDebug/compileOmdroidDebugKotlin/classes}
[ -f "$CLASSES/com/phoshdroid/app/extraction/AssetExtractor.class" ] || {
    echo "no compiled extractor under app/build: run ./gradlew :app:testOmdroidDebugUnitTest first" >&2; exit 1; }
version() { sed -n "s/^$1 = \"\(.*\)\"/\1/p" "$REPO/gradle/libs.versions.toml"; }
jar_of() { find "$CACHE/$1/$2/$3" -name "$2-$3.$4" | head -1; }
ZSTD=$(version zstdJni)
COMPRESS=$(jar_of org.apache.commons commons-compress "$(version commonsCompress)" jar)
STDLIB=$(jar_of org.jetbrains.kotlin kotlin-stdlib "$(version kotlin)" jar)
ZSTD_JAR=$(jar_of com.github.luben zstd-jni "$ZSTD" jar)
ZSTD_AAR=$(jar_of com.github.luben zstd-jni "$ZSTD" aar)
# commons-compress needs commons-io and commons-lang3 at run time; take the newest cached.
IO=$(find "$CACHE/commons-io/commons-io" -name 'commons-io-2.*.jar' ! -name '*sources*' | sort -V | tail -1)
LANG3=$(find "$CACHE/org.apache.commons/commons-lang3" -name 'commons-lang3-3.*.jar' ! -name '*sources*' | sort -V | tail -1)
for f in "$COMPRESS" "$STDLIB" "$ZSTD_JAR" "$ZSTD_AAR" "$IO" "$LANG3"; do [ -f "$f" ] || { echo "missing dependency jar" >&2; exit 1; }; done
D8=$(find "$SDK/build-tools" -name d8 | sort -V | tail -1)
# A jar is a zip; python is on every build host, the JDK's jar tool is not always on PATH.
mkjar() { (cd "$2" && python3 -c 'import shutil, sys; shutil.make_archive(sys.argv[1], "zip", ".")' "$1.part" && mv "$1.part.zip" "$1"); }
PLATFORM=$(find "$SDK/platforms" -name android.jar | sort -V | tail -1)

rm -rf "$OUT/work"; mkdir -p "$OUT/work/app" "$OUT/work/bench" "$OUT/work/aar"
# Only the extraction package and the one class its stamp file refers to.
(cd "$CLASSES" && cp --parents com/phoshdroid/app/extraction/*.class com/phoshdroid/app/storage/GuestTree*.class "$OUT/work/app/")
javac -nowarn -source 17 -target 17 -cp "$OUT/work/app:$COMPRESS:$STDLIB:$ZSTD_JAR:$PLATFORM" -d "$OUT/work/bench" "$HERE/ExtractBench.java"
unzip -q -o "$ZSTD_AAR" classes.jar 'jni/arm64-v8a/*' -d "$OUT/work/aar"
cp "$OUT/work/aar/jni/arm64-v8a/"libzstd-jni-*.so "$OUT/libzstd-jni.so"

# Host jar: the JVM zstd-jni jar carries its own natives.
rm -rf "$OUT/work/host"; mkdir -p "$OUT/work/host"
for j in "$COMPRESS" "$STDLIB" "$ZSTD_JAR" "$IO" "$LANG3"; do (cd "$OUT/work/host" && unzip -q -o "$j" -x 'META-INF/*'); done
cp -r "$OUT/work/app/." "$OUT/work/bench/." "$OUT/work/host/"
mkjar "$OUT/extract-bench.jar" "$OUT/work/host"

# Device dex: the AAR classes instead, natives loaded from the pushed .so.
mkjar "$OUT/work/app.jar" "$OUT/work/app"; mkjar "$OUT/work/bench.jar" "$OUT/work/bench"
"$D8" --min-api 31 --lib "$PLATFORM" --output "$OUT/work" \
    "$OUT/work/app.jar" "$OUT/work/bench.jar" "$OUT/work/aar/classes.jar" "$COMPRESS" "$STDLIB" "$IO" "$LANG3" > "$OUT/work/d8.log" 2>&1 \
    || { tail -20 "$OUT/work/d8.log" >&2; exit 1; }
mv "$OUT/work/classes.dex" "$OUT/extract-bench.dex"
# The extractor names android.system classes; on a desktop JVM the SDK stubs satisfy the verifier.
echo "$OUT/extract-bench.jar:$PLATFORM" > "$OUT/host.classpath"
ls -l "$OUT/extract-bench.jar" "$OUT/extract-bench.dex" "$OUT/libzstd-jni.so"
