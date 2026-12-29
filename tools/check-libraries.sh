#!/bin/sh
# check-libraries.sh <folder with .so files> : every library may only ask for those beside it and for the ones Android gives to apps.
# Anything else loads on the machine that built it and fails, without a word, in the installed app.
set -eu
R=$(command -v llvm-readelf || command -v readelf); bad=0
for f in "$1"/*.so; do
  for n in $("$R" -d "$f" | sed -n 's/.*(NEEDED).*\[\(.*\)\].*/\1/p'); do
    case $n in libc.so|libm.so|libdl.so|liblog.so|libz.so|libandroid.so|libEGL.so|libGLESv2.so|libGLESv3.so|libjnigraphics.so|libmediandk.so|libaaudio.so|libOpenSLES.so|libvulkan.so) ;;
      *) [ -f "$1/$n" ] || { echo "error: $(basename "$f") needs $n, which an installed app does not have" >&2; bad=1; };;
    esac
  done
done
exit $bad
