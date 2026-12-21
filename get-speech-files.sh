#!/usr/bin/env bash
# Downloads the files that are too big for the repository. Run once before building.
set -euo pipefail
cd "$(dirname "$0")"
BASE=https://github.com/k2-fsa/sherpa-onnx/releases/download
MODEL=sherpa-onnx-streaming-zipformer-es-kroko-2025-08-06
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl -fsSL --retry 3 -o "$TMP/engine.aar" "$BASE/v2.0.4/sherpa-onnx-2.0.4.aar"
curl -fsSL --retry 3 -o "$TMP/model.tar.bz2" "$BASE/asr-models/$MODEL.tar.bz2"
sha256sum -c <<SUMS
1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc  $TMP/engine.aar
31b2230a95d23290b308b393da930015a4b2105cb3abb9367aed35f7fcf29cf1  $TMP/model.tar.bz2
SUMS
tar xjf "$TMP/model.tar.bz2" -C "$TMP"
mkdir -p app/libs app/src/main/assets/es
mv "$TMP/engine.aar" app/libs/sherpa-onnx.aar
mv "$TMP/$MODEL"/{encoder.onnx,decoder.onnx,joiner.onnx,tokens.txt} app/src/main/assets/es/
