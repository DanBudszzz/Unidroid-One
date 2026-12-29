#!/usr/bin/env bash
# build-archive.sh <folder with jni.h> <where to put libunidroidarchive.so> [more flags for the linker]: used by tools/build-on-phone.sh, without CMake
set -e; N=$(cd "$(dirname "$0")" && pwd); W=$(mktemp -d); trap 'rm -rf "$W"' EXIT; JNI=$1; OUT=$2; shift 2
F="-O2 -fPIC -fvisibility=hidden -w -ffunction-sections -fdata-sections -include stdio.h -DPLATFORM_CONFIG_H=\"config.h\" -DLIBARCHIVE_STATIC -DLZMA_API_STATIC -DHAVE_STDINT_H -DHAVE_INTTYPES_H -DHAVE_STDBOOL_H -DHAVE_STRING_H -DHAVE_LZMA_H -DHAVE_DECODERS -DHAVE_DECODER_LZMA1 -DHAVE_DECODER_LZMA2 -DHAVE_DECODER_DELTA -DHAVE_DECODER_X86 -DHAVE_DECODER_ARM -DHAVE_DECODER_ARMTHUMB -DHAVE_DECODER_ARM64 -DHAVE_DECODER_POWERPC -DHAVE_DECODER_IA64 -DHAVE_DECODER_SPARC -DHAVE_DECODER_RISCV -DHAVE_CHECK_CRC32 -DTUKLIB_SYMBOL_PREFIX=lzma_ -DSIZEOF_SIZE_T=8 -DTUKLIB_FAST_UNALIGNED_ACCESS -DASSUME_RAM=128"
for d in api common check delta lz lzma rangecoder simple sys; do F="$F -I$N/liblzma/$d"; done
ls "$N"/libarchive/*.c "$N"/liblzma/*/*.c "$N/src/archive.c" | F="$F -I$N/libarchive -I$JNI -I$JNI/linux" W=$W xargs -P 4 -I{} sh -c 'clang $F -c {} -o "$W/$(basename $(dirname {}))-$(basename {}).o"'
clang -shared -Wl,--gc-sections -Wl,-z,max-page-size=16384 -o "$OUT" "$W"/*.o "$@"
