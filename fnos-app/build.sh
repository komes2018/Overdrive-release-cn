#!/usr/bin/env bash
set -euo pipefail
umask 022

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PKG_DIR="$SCRIPT_DIR/pkg"
MANIFEST_FILE="$PKG_DIR/manifest"
MANIFEST_APPNAME="$(awk -F '=' '/^[[:space:]]*appname[[:space:]]*=/{gsub(/^[[:space:]]+|[[:space:]]+$/, "", $2); print $2; exit}' "$MANIFEST_FILE")"
MANIFEST_VERSION="$(awk -F '=' '/^[[:space:]]*version[[:space:]]*=/{gsub(/^[[:space:]]+|[[:space:]]+$/, "", $2); print $2; exit}' "$MANIFEST_FILE")"
if [ -z "$MANIFEST_APPNAME" ] || [ -z "$MANIFEST_VERSION" ]; then
  echo "Error: failed to parse appname/version from $MANIFEST_FILE" >&2
  exit 1
fi
DEFAULT_OUT="$SCRIPT_DIR/dist/${MANIFEST_APPNAME}-${MANIFEST_VERSION}.fpk"
OUT_PATH="${1:-$DEFAULT_OUT}"
if [ -z "${FNPACK_BIN:-}" ]; then
  if [ -x "$HOME/.local/bin/fnpack" ]; then
    FNPACK_BIN="$HOME/.local/bin/fnpack"
  else
    FNPACK_BIN="$(command -v fnpack || echo /usr/local/bin/fnpack)"
  fi
fi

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

XDG_CERT_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/fnpack/certificates"
HOME_CERT_DIR="$HOME/.config/fnpack/certificates"

if [ -n "${FNPACK_KEY:-}" ]; then
  KEY_PATH="$FNPACK_KEY"
elif [ -f "$XDG_CERT_DIR/developer.key" ]; then
  KEY_PATH="$XDG_CERT_DIR/developer.key"
else
  KEY_PATH="$HOME_CERT_DIR/developer.key"
fi

if [ -n "${FNPACK_CERT:-}" ]; then
  CERT_PATH="$FNPACK_CERT"
elif [ -f "$XDG_CERT_DIR/developer.crt" ]; then
  CERT_PATH="$XDG_CERT_DIR/developer.crt"
else
  CERT_PATH="$HOME_CERT_DIR/developer.crt"
fi

echo "Using fnpack: $FNPACK_BIN"
cd "$WORK_DIR/pkg"
# Default to --nosign for community offline / GitHub distribution:
# fnOS developer certificates embed the developer account email in X.509 extension
# 1.3.6.1.4.1.55555.1.2 and require the appname to be registered under that developer
# on developer.fnnas.com (otherwise manual install shows a false "file tampered" error).
# Opt in to developer-cert signing only for Store submission via FNPACK_SIGN=1.
if [ "${FNPACK_SIGN:-0}" = "1" ]; then
  if [ ! -f "$KEY_PATH" ] || [ ! -f "$CERT_PATH" ]; then
    echo "Error: FNPACK_SIGN=1 set, but developer key/cert not found ($KEY_PATH / $CERT_PATH)" >&2
    exit 1
  fi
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
