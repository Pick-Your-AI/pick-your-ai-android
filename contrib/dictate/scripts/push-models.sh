#!/usr/bin/env bash
# Push the two model dirs into the app's external files dir (no storage permission needed).
set -euo pipefail
cd "$(dirname "$0")/.."
PKG=ai.pickyour.dictate
DST=/sdcard/Android/data/$PKG/files/models
adb shell mkdir -p "$DST"
for d in sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8 kokoro-int8-multi-lang-v1_1; do
  echo "pushing $d"; adb push "models/$d" "$DST/"
done
adb shell du -sh "$DST"/*
