#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
bash scripts/check-no-destructive-room.sh
python3 tools/verify_spdx.py --check-tool
python3 tools/check_phase0_packaging.py --source
