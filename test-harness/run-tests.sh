#!/usr/bin/env bash
# Build the anticheat, start a local Paper 1.21.1 test server, run every bot profile under
# 50/120/200 ms simulated latency and print the detection / false-positive scorecard.
# All arguments are passed to run_tests.py (see --help). First run needs --accept-eula.
set -euo pipefail
cd "$(dirname "$0")"
if command -v python3 >/dev/null 2>&1; then PY=python3; else PY=python; fi
exec "$PY" run_tests.py "$@"
