#!/usr/bin/env bash
# Leak-prevention gate: scan tracked (or staged) text files with regexes only.
# No real identifiers are hard-coded in this script.
# Hit -> print file:line and exit 1.
# Usage: bash scripts/hygiene_check.sh [--staged]
set -u
ROOT="$(git rev-parse --show-toplevel)" || exit 2
cd "$ROOT" || exit 2
if [ "${1:-}" = "--staged" ]; then
  mapfile -d '' -t FILES < <(git diff --cached --name-only --diff-filter=ACM -z)
else
  mapfile -d '' -t FILES < <(git ls-files -z)
fi
EXCLUDE_RE='^(\.gitignore|scripts/hygiene_check\.sh|\.githooks/pre-commit)$'
PATTERNS=(
  'IPV4|(?<![0-9.])(?!(?:127\.0\.0\.1|0\.0\.0\.0)(?![0-9.]))(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9][0-9]|[1-9])(?:\.(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}(?![0-9.])'
  'MAC|(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:])'
  'USERPATH|[A-Za-z]:[\\/]+Users[\\/]|/c/Users/|/Users/[A-Za-z0-9._-]+/'
  'ADB_SERIAL|(?i)(?:usb|adb\s+-s|adb\s+序列号|序列号|serial|设备序列号?)[\s`：:]*?(?=[0-9a-f]*[a-f])(?=[0-9a-f]*[0-9])[0-9a-f]{8}(?![0-9A-Za-z])'
  'ADB_NAME|(?i)\badb-[0-9a-f]{8}\b'
  'LOCALDIR|(^|[^A-Za-z0-9_<])_local/'
)
hits=0
for f in "${FILES[@]}"; do
  [ -f "$f" ] || continue
  if printf '%s' "$f" | grep -Eq "$EXCLUDE_RE"; then continue; fi
  for pat in "${PATTERNS[@]}"; do
    name="${pat%%|*}"; re="${pat#*|}"
    while IFS= read -r line; do
      [ -n "$line" ] || continue
      echo "HYGIENE[$name] $line"
      hits=$((hits+1))
    done < <(grep -PHnI -e "$re" -- "$f" 2>/dev/null || true)
  done
done
if [ "$hits" -gt 0 ]; then
  echo "hygiene_check: FAIL ($hits hits). Use placeholders (<USER>/<HOME>/<LAN_IP>/<CAR_MAC>/<ADB_SERIAL>/<LOCAL>/<WORKSPACE>); raw evidence only in <LOCAL>/." >&2
  exit 1
fi
echo "hygiene_check: OK (0 hits)"
