#!/usr/bin/env bash
# make-fix.sh <private key .pem> <number> <first app version> <last app version> <"what it repairs" ...>
# Puts the bridge and the list of tested games that lie in the app's assets into fixes/ and signs the list. The key never belongs into the repository.
# Number 0 is a list without a fix: apps that ask hear that everything is up to date.
set -eu; cd "$(dirname "$0")/.."; KEY=$1; N=$2; A=$3; B=$4; shift 4; mkdir -p fixes; F=bridge-$N.dll; T=tested-$N.txt
for f in fixes/bridge-*.dll fixes/tested-*.txt; do [ -f "$f" ] || continue; git rm -q --cached --ignore-unmatch "$f"; rm -f "$f"; done   # only the newest is needed
[ "$N" = 0 ] || { cp app/src/main/assets/engine-bridge/Unidroid.Compat.EngineBridge.dll "fixes/$F"; cp app/src/main/assets/tested.txt "fixes/$T"; }
python3 -I - "$N" "$A" "$B" "$F" "$T" "$@" <<'PY'
import sys, json, datetime, hashlib
n, a, b, f, t = sys.argv[1:6]
parts = [{"name": k, "file": x, "sha256": hashlib.sha256(open('fixes/' + x, 'rb').read()).hexdigest()} for k, x in (("bridge.dll", f), ("tested.txt", t))] if n != '0' else []
open('fixes/fixes.json', 'w').write(json.dumps({"format": 1, "number": int(n), "date": datetime.date.today().isoformat(), "firstApp": int(a), "lastApp": int(b), "repairs": sys.argv[6:], "parts": parts}, indent=1, ensure_ascii=False) + "\n")
PY
openssl dgst -sha256 -sign "$KEY" fixes/fixes.json | base64 -w0 > fixes/fixes.json.sig; echo >> fixes/fixes.json.sig; cat fixes/fixes.json
