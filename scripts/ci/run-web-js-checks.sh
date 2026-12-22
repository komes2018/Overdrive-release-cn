#!/usr/bin/env bash
set -euo pipefail

shopt -s nullglob

shared_js=(app/src/main/assets/web/shared/*.js)
if [ "${#shared_js[@]}" -eq 0 ]; then
  echo "ERROR: No files found matching app/src/main/assets/web/shared/*.js" >&2
  exit 1
fi
mapfile -t shared_js < <(printf '%s\n' "${shared_js[@]}" | sort)

echo "Checking syntax of ${#shared_js[@]} web/shared JS files..."
for f in "${shared_js[@]}"; do
  node --check "$f"
done
echo "OK: ${#shared_js[@]} web/shared JS files passed node --check"

harnesses=(app/src/test/js/*.js)
if [ "${#harnesses[@]}" -eq 0 ]; then
  echo "ERROR: No files found matching app/src/test/js/*.js" >&2
  exit 1
fi
mapfile -t harnesses < <(printf '%s\n' "${harnesses[@]}" | sort)

echo "Running ${#harnesses[@]} JS harness tests..."
for f in "${harnesses[@]}"; do
  echo "-> $f"
  node "$f"
done
echo "OK: ${#harnesses[@]} JS harness tests passed"
