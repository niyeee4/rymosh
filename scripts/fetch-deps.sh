#!/bin/bash
# Fetch the dependencies that are not committed: ncnn and the RIFE 4.6 model.
# Override the ncnn tag with NCNN_TAG=<tag>.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NCNN_TAG="${NCNN_TAG:-20250916}"
NCNN_DIR="$ROOT/third_party/ncnn"
MODEL_DIR="$ROOT/androidApp/src/main/assets/models/rife-v4.6"
MODEL_URL="https://raw.githubusercontent.com/nihui/rife-ncnn-vulkan/master/models/rife-v4.6"

if [ -d "$NCNN_DIR/src" ]; then
  echo "ncnn already present: $NCNN_DIR"
else
  git clone --recursive --depth 1 --branch "$NCNN_TAG" \
    https://github.com/Tencent/ncnn "$NCNN_DIR"
  rm -rf "$NCNN_DIR/.git"
fi

mkdir -p "$MODEL_DIR"
for f in flownet.param flownet.bin; do
  if [ ! -f "$MODEL_DIR/$f" ]; then
    curl -fL -o "$MODEL_DIR/$f" "$MODEL_URL/$f"
  fi
done
echo "Dependencies ready"
