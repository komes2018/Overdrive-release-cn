#!/usr/bin/env bash
set -euo pipefail
umask 022

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PKG_DIR="$SCRIPT_DIR/pkg"
DEFAULT_OUT="$SCRIPT_DIR/dist/overdrive-fnos-2.0.0.fpk"
OUT_PATH="${1:-$DEFAULT_OUT}"
FNPACK_BIN="${FNPACK_BIN:-$(command -v fnpack || echo /usr/local/bin/fnpack)}"

if [ ! -x "$FNPACK_BIN" ]; then
  echo "Error: fnpack binary not found at $FNPACK_BIN" >&2
  exit 1
fi

# Clean temporary build leftovers before packaging
rm -rf "$PKG_DIR/app/server/__pycache__" "$PKG_DIR/app.tgz"

# Normalize permissions so fnOS package user (run-as: package) can read/execute everything cleanly
find "$PKG_DIR" -type d -exec chmod 755 {} +
find "$PKG_DIR" -type f -exec chmod 644 {} +
chmod 755 "$PKG_DIR"/cmd/* "$PKG_DIR/app/server/overdrive_gateway.py"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR" "$PKG_DIR/app.tgz"' EXIT
cp -a "$PKG_DIR" "$WORK_DIR/pkg"

KEY_PATH="${FNPACK_KEY:-$HOME/.config/fnpack/certificates/developer.key}"
CERT_PATH="${FNPACK_CERT:-$HOME/.config/fnpack/certificates/developer.crt}"

cd "$WORK_DIR/pkg"
# Default to --nosign for community offline / GitHub distribution:
# fnOS developer certificates embed the developer account email in X.509 extension
# 1.3.6.1.4.1.55555.1.2 and require the appname to be registered under that developer
# on developer.fnnas.com (otherwise manual install shows a false "file tampered" error).
# Opt in to developer-cert signing only for Store submission via FNPACK_SIGN=1.
if [ "${FNPACK_SIGN:-0}" = "1" ] && [ -f "$KEY_PATH" ] && [ -f "$CERT_PATH" ]; then
  echo "Building signed .fpk with developer certificate (FNPACK_SIGN=1)..."
  "$FNPACK_BIN" build -d "$WORK_DIR/pkg" --key "$KEY_PATH" --cert "$CERT_PATH"
else
  echo "Building clean community .fpk (--nosign)..."
  "$FNPACK_BIN" build --nosign -d "$WORK_DIR/pkg"
fi

BUILT_FPK="$(ls -1t "$WORK_DIR"/pkg/*.fpk "$WORK_DIR"/*.fpk 2>/dev/null | head -n 1 || true)"
if [ -z "$BUILT_FPK" ] || [ ! -f "$BUILT_FPK" ]; then
  echo "Error: fnpack build did not produce an .fpk file" >&2
  ls -la "$WORK_DIR" "$WORK_DIR/pkg" >&2
  exit 1
fi

mkdir -p "$(dirname "$OUT_PATH")"
mv -f "$BUILT_FPK" "$OUT_PATH"
chmod 644 "$OUT_PATH"
echo "Built: $OUT_PATH ($(stat -c%s "$OUT_PATH") bytes)"
sha256sum "$OUT_PATH"
