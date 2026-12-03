#!/usr/bin/env bash
# Runs every supabase/tests/*-check.sql against the local database.
# Each check raises its report as an exception message (supabase db query only
# returns the last statement); every report line must start with PASS.
set -u
cd "$(dirname "$0")/.."

shopt -s nullglob
files=(supabase/tests/*-check.sql)
if [ ${#files[@]} -eq 0 ]; then
  echo "no checks found in supabase/tests/*-check.sql" >&2
  exit 1
fi

status=0
for f in "${files[@]}"; do
  echo "== $f"
  out=$(supabase db query --local --output-format text -f "$f" 2>&1)
  echo "$out"
  lines=$(printf '%s\n' "$out" | grep -E '^[[:space:]]*(PASS|FAIL)' || true)
  if [ -z "$lines" ]; then
    echo "FAIL: $f produced no PASS/FAIL lines" >&2
    status=1
  elif printf '%s\n' "$lines" | grep -qv '^[[:space:]]*PASS'; then
    status=1
  fi
done
exit $status
