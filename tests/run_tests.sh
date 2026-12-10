#!/usr/bin/env bash
# Offscreen UI tests. No display, no network, no real downloads.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
export QT_QPA_PLATFORM=offscreen
export PYTHONPATH="$root${PYTHONPATH:+:$PYTHONPATH}"
# Keep the tests away from the real user settings and history.
export XDG_CONFIG_HOME="$work/config"
cd "$work"
for t in test_ui_motion.py test_yank_ui.py test_cli.py; do
    echo "== $t"
    python "$root/tests/$t"
done
