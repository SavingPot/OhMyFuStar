#!/usr/bin/env bash
# Build the Tauri desktop app and refresh its menu entry.
# Usage: desktop/build.sh [--release]
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR/src-tauri"

MODE=""
if [ "${1:-}" = "--release" ]; then
  MODE="--release"
fi

cargo build $MODE
BIN="target/$( [ -n "$MODE" ] && echo release || echo debug )/ohmyfustar-desktop"
echo "binary: desktop/src-tauri/$BIN"

# Install/refresh the launcher entry so the app shows up in the desktop
# launcher (Starter/fuzzel/rofi...) with the freshly built binary.
DESKTOP_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
ENTRY_SRC="$SCRIPT_DIR/ohmyfustar.desktop"
if [ -f "$ENTRY_SRC" ]; then
  mkdir -p "$DESKTOP_DIR"
  sed "s#^Exec=.*#Exec=$PWD/$BIN#" "$ENTRY_SRC" \
    > "$DESKTOP_DIR/dev.ohmyfustar.desktop.desktop"
  update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
  echo "desktop entry: $DESKTOP_DIR/dev.ohmyfustar.desktop.desktop"
fi