#!/usr/bin/env bash
# Builds the installable app without Gradle, for example in Termux: needs java 17+, clang, aapt2, and d8.jar + apksigner.jar.
#   build-on-phone.sh <android.jar> <folder with the Kotlin compiler and library jars> <engine APK or -> <output.apk>
# UNIDROID_KEYSTORE: the signing key to use. UNIDROID_UPDATES: the GitHub repository (owner/name) its Updates screen looks at.
set -eu
SDK=$1; JARS=$2; ENGINE=$3; OUT=$4
ROOT=$(cd "$(dirname "$0")/.." && pwd); T=${D8_DIR:-$PREFIX/share/java}; W=$(mktemp -d "${TMPDIR:-$HOME}/unidroid-build.XXXXXX"); trap 'rm -rf "$W"' EXIT
CODE=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' "$ROOT/app/build.gradle.kts"); NAME=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$ROOT/app/build.gradle.kts")
mkdir -p "$W/gen" "$W/cls" "$W/dex" "$W/assets" "$W/tmp"; cp -r "$ROOT/app/src/main/assets/." "$W/assets/"; rm -rf "$W/assets/engine"
if [ "$ENGINE" != - ]; then mkdir "$W/assets/engine"; cp "$ENGINE" "$W/assets/engine/"; fi
sed -e '0,/<manifest/s//<manifest package="dev.unidroid"/' -e '0,/<application/s//<application android:extractNativeLibs="false"/' ${UNIDROID_UPDATES:+-e "/dev.unidroid.updates/s|android:value=\"[^\"]*\"|android:value=\"$UNIDROID_UPDATES\"|"} "$ROOT/app/src/main/AndroidManifest.xml" > "$W/AndroidManifest.xml"
aapt2 compile --dir "$ROOT/app/src/main/res" -o "$W/res.zip"
aapt2 link -I "$SDK" --manifest "$W/AndroidManifest.xml" --min-sdk-version 24 --target-sdk-version 34 --version-code "$CODE" --version-name "$NAME" -A "$W/assets" -0 apk --java "$W/gen" -o "$W/base.apk" "$W/res.zip"
# the shader converter (native/CMakeLists.txt does the same for Gradle builds)
mkdir -p "$W/lib/arm64-v8a" "$W/o"; H=$ROOT/native/hlslcc; JNI=$(dirname "$(find -L "$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")" "$PREFIX/include" "$PREFIX/lib/jvm" -name jni.h 2>/dev/null | head -1)")
ls "$H"/src/*.cpp "$H"/src/cbstring/*.c "$ROOT/native/src/shader.cpp" "$ROOT/native/src/libraries.cpp" "$ROOT/native/src/loops.cpp" "$ROOT/native/src/emote.cpp" "$ROOT/native/src/watch.cpp" "$ROOT/native/src/pictures.cpp" "$ROOT"/native/etcpak/*.cpp "$ROOT/native/etcpak/bcdec.c" | W=$W H=$H JNI=$JNI xargs -P 4 -I{} sh -c 'O=-O2; case {} in *.c) C="clang";; */loops.cpp|*/emote.cpp|*/watch.cpp) C="clang++ -std=c++17";; */pictures.cpp|*/etcpak/*.cpp) C="clang++ -std=c++17"; O=-O3;; *) C="clang++ -std=c++11";; esac
  $C $O -fPIC -fvisibility=hidden -w -I"$H" -I"$H/include" -I"$H/src" -I"$H/src/internal_includes" -I"$H/src/cbstring" -I"$H/../etcpak" -I"$JNI" -I"$JNI/linux" -c {} -o "$W/o/$(basename {}).o"'
# Android's zlib is called libz.so. Termux's own is libz.so.1, which no installed app can find: link against an empty stand-in with Android's name.
mkdir "$W/z"; echo 'void inflateInit2_(void){} void inflate(void){} void inflateEnd(void){} void inflateInit_(void){} void inflateReset(void){} void inflateSetDictionary(void){} void crc32(void){} void deflate(void){} void deflateInit2_(void){} void deflateEnd(void){} void deflateSetDictionary(void){}' > "$W/z/z.c"; clang -shared -nostdlib -w -Wl,-soname,libz.so -o "$W/z/libz.so" "$W/z/z.c"
clang++ -shared -Wl,-z,max-page-size=16384 -o "$W/lib/arm64-v8a/libunidroidshader.so" "$W"/o/*.o "$W/z/libz.so" -llog; cp "$PREFIX/lib/libc++_shared.so" "$W/lib/arm64-v8a/"
P=$ROOT/native/purismcore; for v in 5 6; do clang -std=c11 -O2 -fPIC -w -shared -Wl,-z,max-page-size=16384 $([ $v = 5 ] && echo -DPSM_COMPAT_VERSION=0x05010000L) -I"$P/include" -I"$P/src" -o "$W/lib/arm64-v8a/libpurismcore$v.so" "$P"/src/*.c -lm; done
mkdir -p "$W/ow"; B=$ROOT/native/libwebp; ls "$B"/src/*/*.c "$B"/sharpyuv/*.c | W=$W B=$B xargs -P 4 -I{} sh -c 'clang -O2 -fPIC -fvisibility=hidden -w -DWEBP_USE_THREAD -I"$B" -I"$B/src" -c {} -o "$W/ow/$(basename {}).o"'
clang -shared -Wl,-z,max-page-size=16384 -o "$W/lib/arm64-v8a/libunidroidwebp.so" "$W"/ow/*.o -lm
bash "$ROOT/native/build-sound.sh" "$W/lib/arm64-v8a/libunidroidsound.so" &
bash "$ROOT/native/build-archive.sh" "$JNI" "$W/lib/arm64-v8a/libunidroidarchive.so" "$W/z/libz.so" -Wl,--no-undefined
wait $!   # the sound library
# Termux writes its own folder into libraries as the place to look for others; an installed app has to look beside itself
python3 -I - "$W"/lib/arm64-v8a/*.so <<'PY'
import sys, re
for f in sys.argv[1:]:
    b = open(f, 'rb').read(); b = re.sub(rb'/data/data/com\.termux/files/usr/[^\0]*(?=\0)', lambda m: b'$ORIGIN'.ljust(len(m[0]), b'\0'), b); open(f, 'wb').write(b)
PY
chmod 644 "$W"/lib/arm64-v8a/*
sh "$ROOT/tools/check-libraries.sh" "$W/lib/arm64-v8a"
LIBS=$(ls "$JARS"/annotation-jvm-*.jar "$JARS"/xz-*.jar "$JARS"/kotlin-stdlib-[0-9]*.jar | tr '\n' ':')
SRC="$ROOT/app/src/main/java $ROOT/tools/android-controls/src/main/java $W/gen"
java -Xmx1200m -Djava.io.tmpdir="$W/tmp" -cp "$JARS/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn -jvm-target 17 -cp "$LIBS$SDK" -d "$W/cls" $SRC 2>&1 | grep -vi jansi | grep -E "error|exception" && exit 1
find $SRC -name '*.java' > "$W/java.txt"; javac -nowarn --release 17 -cp "$W/cls:$LIBS$SDK" -d "$W/cls" @"$W/java.txt"
(cd "$W/cls" && jar cf "$W/app.jar" .)
java -Xmx1200m -cp "$T/d8.jar" com.android.tools.r8.D8 --release --min-api 24 --lib "$SDK" --output "$W/dex" "$W/app.jar" $(echo "$LIBS" | tr ':' ' ')
python3 -I - "$W" "$W/unsigned.apk" <<'PY'
import sys, zipfile, os
w, out = sys.argv[1:]
z = zipfile.ZipFile(out, 'w')
def add(name, data, store, align):
    i = zipfile.ZipInfo(name, (2024, 1, 1, 0, 0, 0)); i.compress_type = zipfile.ZIP_STORED if store else zipfile.ZIP_DEFLATED
    if store:   # Android maps stored files straight from the APK: their data must be aligned
        at = z.fp.tell() + 30 + len(name.encode()); pad = -at % align
        if pad: pad += align if pad < 4 else 0; i.extra = b'\x35\xd9' + (pad - 4).to_bytes(2, 'little') + bytes(pad - 4)
    z.writestr(i, data)
base = zipfile.ZipFile(w + '/base.apk')
for n in base.infolist(): add(n.filename, base.read(n), n.compress_type == 0, 4)
for d in sorted(os.listdir(w + '/dex')): add(d, open(w + '/dex/' + d, 'rb').read(), False, 4)
for n in sorted(os.listdir(w + '/lib/arm64-v8a')): add('lib/arm64-v8a/' + n, open(w + '/lib/arm64-v8a/' + n, 'rb').read(), True, 16384)
z.close()
PY
# your own key, made once; Android only installs an update over an app that was signed with the same one
KEY=${UNIDROID_KEYSTORE:-$HOME/.unidroid-build.keystore}; [ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Unidroid build" > /dev/null 2>&1
java -Xmx1200m -jar "$T/apksigner.jar" sign --ks "$KEY" --ks-pass pass:android --ks-key-alias androiddebugkey --alignment-preserved true --min-sdk-version 24 --out "$OUT" "$W/unsigned.apk"
java -jar "$T/apksigner.jar" verify --min-sdk-version 24 --print-certs "$OUT" | grep -m1 SHA-256
rm -f "$OUT.idsig"; ls -l "$OUT"
