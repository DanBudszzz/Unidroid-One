#!/usr/bin/env bash
# build-sound.sh <where to put libunidroidsound.so> [more flags for the compiler]: used by tools/build-on-phone.sh, without CMake
set -e; N=$(cd "$(dirname "$0")" && pwd); W=$(mktemp -d); trap 'rm -rf "$W"' EXIT; OUT=$1; shift; D=$N/decoders
C="-O2 -fPIC -std=gnu99 -ffunction-sections -fdata-sections -fvisibility=hidden -w -DVGM_USE_VORBIS -I$D/vgmstream -I$D/ogg/include -I$D/vorbis/include -I$D/vorbis/lib $*"
P="-O2 -fPIC -std=c++17 -ffunction-sections -fdata-sections -fvisibility=hidden -w -I$D/vgmstream $*"
{ find "$D" -name '*.c'; ls "$N"/src/sound/*.cpp; } | C="$C" P="$P" W=$W N=$N xargs -P 6 -I{} sh -c 'o=$W/$(echo {} | sed "s|$N/||" | tr / _).o; case {} in *.cpp) clang++ $P -c {} -o $o;; *) clang $C -c {} -o $o;; esac'
clang++ -shared -s -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--no-undefined $* -o "$OUT" "$W"/*.o -lOpenSLES -llog -lm
