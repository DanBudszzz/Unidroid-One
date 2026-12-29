cmake_minimum_required(VERSION 3.22)
project(unidroid C CXX)

set(CMAKE_C_STANDARD 11)

# libunidroidshader.so: turns a PC game's Direct3D shaders into OpenGL ES ones (src/shader.cpp around Unity's own converter,
# hlslcc/), and the calculating loops in a game's code into machine code (src/loops.cpp). src/watch.cpp notes what a game did
# when it stopped by itself. src/emote.cpp draws moving
# characters of the E-mote kind (.psb). src/pictures.cpp packs pictures on their way to the graphics chip (etcpak/, BSD).
file(GLOB ETCPAK_SOURCES etcpak/*.cpp etcpak/bcdec.c)
file(GLOB HLSLCC_SOURCES hlslcc/src/*.cpp hlslcc/src/cbstring/*.c)
add_library(unidroidshader SHARED src/shader.cpp src/libraries.cpp src/loops.cpp src/watch.cpp src/emote.cpp src/pictures.cpp ${HLSLCC_SOURCES} ${ETCPAK_SOURCES})
target_include_directories(unidroidshader PRIVATE etcpak hlslcc hlslcc/include hlslcc/src hlslcc/src/internal_includes hlslcc/src/cbstring)
target_compile_options(unidroidshader PRIVATE -O2 -fvisibility=hidden -w)
set_target_properties(unidroidshader PROPERTIES CXX_STANDARD 11)
set_source_files_properties(src/loops.cpp src/watch.cpp src/emote.cpp PROPERTIES COMPILE_OPTIONS -std=c++17)
set_source_files_properties(src/pictures.cpp etcpak/ProcessRGB.cpp etcpak/Decode.cpp etcpak/Dither.cpp etcpak/Tables.cpp PROPERTIES COMPILE_OPTIONS "-std=c++17;-O3")
target_link_libraries(unidroidshader z log)
target_link_options(unidroidshader PRIVATE -Wl,-z,max-page-size=16384)

# libpurismcore5.so, libpurismcore6.so: moving characters of Live2D's kind (.moc3), for games that bring Live2D's own library
# for PCs (runtime/GameLibraries.kt). Two of them because its functions changed with version 6.
file(GLOB PURISM_SOURCES purismcore/src/*.c)
foreach(v 5 6)
    add_library(purismcore${v} SHARED ${PURISM_SOURCES})
    target_include_directories(purismcore${v} PRIVATE purismcore/include purismcore/src)
    target_compile_options(purismcore${v} PRIVATE -O2 -w)
    target_link_libraries(purismcore${v} m)
    target_link_options(purismcore${v} PRIVATE -Wl,-z,max-page-size=16384)
endforeach()
target_compile_definitions(purismcore5 PRIVATE PSM_COMPAT_VERSION=0x05010000L)

# libunidroidwebp.so: WebP pictures, for games that bring Google's own library for PCs (runtime/GameLibraries.kt).
file(GLOB WEBP_SOURCES libwebp/src/*/*.c libwebp/sharpyuv/*.c)
add_library(unidroidwebp SHARED ${WEBP_SOURCES})
target_include_directories(unidroidwebp PRIVATE libwebp libwebp/src)
target_compile_definitions(unidroidwebp PRIVATE WEBP_USE_THREAD)
target_compile_options(unidroidwebp PRIVATE -O2 -fvisibility=hidden -w)
target_link_libraries(unidroidwebp m)
target_link_options(unidroidwebp PRIVATE -Wl,-z,max-page-size=16384)

# libunidroidarchive.so: 7z and RAR files (src/archive.c around the reading parts of libarchive and liblzma, io/GameArchive.kt).
file(GLOB ARCHIVE_SOURCES libarchive/*.c liblzma/*/*.c)
add_library(unidroidarchive SHARED src/archive.c ${ARCHIVE_SOURCES})
target_include_directories(unidroidarchive PRIVATE libarchive)
foreach(d api common check delta lz lzma rangecoder simple sys)
    target_include_directories(unidroidarchive PRIVATE liblzma/${d})
endforeach()
target_compile_definitions(unidroidarchive PRIVATE PLATFORM_CONFIG_H="config.h" LIBARCHIVE_STATIC LZMA_API_STATIC HAVE_STDINT_H HAVE_INTTYPES_H HAVE_STDBOOL_H HAVE_STRING_H HAVE_LZMA_H HAVE_DECODERS HAVE_DECODER_LZMA1 HAVE_DECODER_LZMA2
    HAVE_DECODER_DELTA HAVE_DECODER_X86 HAVE_DECODER_ARM HAVE_DECODER_ARMTHUMB HAVE_DECODER_ARM64 HAVE_DECODER_POWERPC HAVE_DECODER_IA64 HAVE_DECODER_SPARC HAVE_DECODER_RISCV HAVE_CHECK_CRC32 TUKLIB_SYMBOL_PREFIX=lzma_ SIZEOF_SIZE_T=8 TUKLIB_FAST_UNALIGNED_ACCESS ASSUME_RAM=128)
target_compile_options(unidroidarchive PRIVATE -O2 -fvisibility=hidden -w -ffunction-sections -fdata-sections "SHELL:-include stdio.h")
target_link_libraries(unidroidarchive z)
target_link_options(unidroidarchive PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

# libunidroidsound.so: plays the sound of games made with FMOD Studio, Wwise or CRIWARE (src/sound, around the reading parts of vgmstream).
file(GLOB_RECURSE DECODER_SOURCES decoders/*.c)
file(GLOB SOUND_SOURCES src/sound/*.cpp)
add_library(unidroidsound SHARED ${SOUND_SOURCES} ${DECODER_SOURCES})
set_target_properties(unidroidsound PROPERTIES CXX_STANDARD 17)
target_include_directories(unidroidsound PRIVATE decoders/vgmstream decoders/ogg/include decoders/vorbis/include decoders/vorbis/lib)
target_compile_definitions(unidroidsound PRIVATE VGM_USE_VORBIS)
target_compile_options(unidroidsound PRIVATE -O2 -fvisibility=hidden -w -ffunction-sections -fdata-sections $<$<COMPILE_LANGUAGE:C>:-std=gnu99>)
target_link_libraries(unidroidsound OpenSLES log m)
target_link_options(unidroidsound PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
