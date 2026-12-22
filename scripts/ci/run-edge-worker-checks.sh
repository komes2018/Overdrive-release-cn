#!/usr/bin/env bash
set -euo pipefail

node --check edge-worker/src/worker.js
node --test edge-worker/test/worker.test.mjs
