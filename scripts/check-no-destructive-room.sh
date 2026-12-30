#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if grep -R -n -E 'fallbackToDestructiveMigration(OnDowngrade)?' \
    --include='*.kt' --include='*.java' "$ROOT/app/src/main"; then
  echo "ERROR: destructive Room fallback is forbidden" >&2
  exit 1
fi
echo "No destructive Room fallback found."
