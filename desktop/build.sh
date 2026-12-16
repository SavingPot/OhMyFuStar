#!/usr/bin/env bash
# Build the Tauri desktop app.
# Usage: desktop/build.sh [--release]
set -euo pipefail
cd "$(dirname "$0")/src-tauri"

MODE=""
if [ "${1:-}" = "--release" ]; then
  MODE="--release"
fi

cargo build $MODE
BIN="target/$( [ -n "$MODE" ] && echo release || echo debug )/ohmyfustar-desktop"
echo "binary: desktop/src-tauri/$BIN"