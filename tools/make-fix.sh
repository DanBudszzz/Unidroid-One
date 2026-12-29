#!/usr/bin/env bash
# make-fix.sh <private key .pem> <number> <first app version> <last app version> <"what it repairs" ...>
# Puts the bridge that lies in the app's assets into fixes/ and signs the list. The key never belongs into the repository.
# Number 0 is a list without a fix: apps that ask hear that everything is up to date.
set -eu; cd "$(dirname "$0")/.."; KEY=$1; N=$2; A=$3; B=$4; shift 4; mkdir -p fixes; F=bridge-$N.dll
[ "$N" = 0 ] || cp app/src/main/assets/engine-bridge/Unidroid.Compat.EngineBridge.dll "fixes/$F"; for f in fixes/bridge-*.dll; do [ "$f" = "fixes/$F" ] || git rm -q --cached --ignore-unmatch "$f"; done; find fixes -name 'bridge-*.dll' ! -name "$F" -delete
python3 -I - "$N" "$A" "$B" "$F" "$([ "$N" = 0 ] || sha256sum "fixes/$F" | cut -d' ' -f1)" "$@" <<'PY'
import sys, json, datetime
n, a, b, f, h = sys.argv[1:6]
open('fixes/fixes.json', 'w').write(json.dumps({"format": 1, "number": int(n), "date": datetime.date.today().isoformat(), "firstApp": int(a), "lastApp": int(b), "repairs": sys.argv[6:], "parts": [{"name": "bridge.dll", "file": f, "sha256": h}] if h else []}, indent=1, ensure_ascii=False) + "\n")
PY
openssl dgst -sha256 -sign "$KEY" fixes/fixes.json | base64 -w0 > fixes/fixes.json.sig; echo >> fixes/fixes.json.sig; cat fixes/fixes.json
