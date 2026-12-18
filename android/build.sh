#!/usr/bin/env bash
set -euo pipefail
umask 077
cd -- "$(dirname -- "$0")"
exec "${PYTHON:-python3}" -IB build.py "$@"
