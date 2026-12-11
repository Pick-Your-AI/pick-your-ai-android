#!/usr/bin/env bash
# Fetch the sherpa-onnx 2.0.2 Android AAR (Apache-2.0) from the upstream release and verify it.
# The binary is not committed: it is 52 MB and the repo keeps third-party binaries out of source.
set -euo pipefail
cd "$(dirname "$0")/.."
URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.2/sherpa-onnx-2.0.2.aar
SHA=6420cfb86c2ef8462dadd77b2202b7430487bdfb2bc715e9ce2864871209a80e
OUT=app/libs/sherpa-onnx-2.0.2.aar
mkdir -p app/libs
[ -f "$OUT" ] || curl -fL --retry 3 -o "$OUT" "$URL"
echo "$SHA  $OUT" | sha256sum -c -
