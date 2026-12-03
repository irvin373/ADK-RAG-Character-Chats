#!/usr/bin/env bash
# End-to-end smoke test for the chat edge function. See README "Bootstrap".
#
# Env: SUPABASE_URL, SUPABASE_ANON_KEY, SUPABASE_SERVICE_ROLE_KEY, TEST_USER_JWT,
#      and SESSION_ID or CHARACTER_ID (optional SCENARIO_ID).
# The daily cap counts the user's turns for the UTC day, so the over-cap step
# sets max_turns_per_day to the number of turns already used today. The
# original value is always restored by a trap. Keys are never printed.
# WARNING: chat_config is global; during the over-cap step every user in the
# project is capped. Never run against production with real traffic.
set -euo pipefail

fail() { echo "FAIL: $*" >&2; exit 1; }
need() { [ -n "${!1:-}" ] || fail "missing env var $1"; }
for v in SUPABASE_URL SUPABASE_ANON_KEY SUPABASE_SERVICE_ROLE_KEY TEST_USER_JWT; do need "$v"; done
command -v curl >/dev/null || fail "curl is required"
command -v jq >/dev/null || fail "jq is required"
[ -n "${SESSION_ID:-}" ] || [ -n "${CHARACTER_ID:-}" ] || fail "set SESSION_ID or CHARACTER_ID"

BASE="${SUPABASE_URL%/}"
TMP=$(mktemp -d)
ORIGINAL_CAP=""

new_uuid() {
  if command -v uuidgen >/dev/null; then uuidgen | tr 'A-Z' 'a-z'; else cat /proc/sys/kernel/random/uuid; fi
}

svc() { # method path [curl args...] - service-role PostgREST call
  local m="$1" p="$2"; shift 2
  curl -sS -X "$m" "$BASE/rest/v1/$p" \
    -H "apikey: $SUPABASE_SERVICE_ROLE_KEY" \
    -H "Authorization: Bearer $SUPABASE_SERVICE_ROLE_KEY" "$@"
}

set_cap() {
  svc PATCH "chat_config?id=eq.true" -H 'Content-Type: application/json' \
    -H 'Prefer: return=minimal' -d "{\"max_turns_per_day\": $1}" -o /dev/null -f
}

cleanup() {
  local rc=$?
  trap - EXIT
  if [ -n "$ORIGINAL_CAP" ]; then
    if set_cap "$ORIGINAL_CAP"; then
      echo "restored max_turns_per_day=$ORIGINAL_CAP"
    else
      echo "FAIL: could not restore max_turns_per_day=$ORIGINAL_CAP; restore it manually" >&2
      rc=1
    fi
  fi
  rm -rf "$TMP"
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

ORIGINAL_CAP=$(svc GET "chat_config?select=max_turns_per_day" -f | jq -r '.[0].max_turns_per_day // empty')
[ -n "$ORIGINAL_CAP" ] || fail "could not read chat_config"
[ "$ORIGINAL_CAP" -ge 1 ] || fail "max_turns_per_day is $ORIGINAL_CAP (<1); a previous run may have failed to restore it. Fix it manually (default 100) and retry"

# --- session
if [ -z "${SESSION_ID:-}" ]; then
  body=$(jq -n --arg c "$CHARACTER_ID" --arg s "${SCENARIO_ID:-}" \
    '{p_character_id:$c} + (if $s == "" then {} else {p_scenario_id:$s} end)')
  SESSION_ID=$(curl -sS -f -X POST "$BASE/rest/v1/rpc/start_chat_session" \
    -H "apikey: $SUPABASE_ANON_KEY" -H "Authorization: Bearer $TEST_USER_JWT" \
    -H 'Content-Type: application/json' -d "$body" | jq -r '.') || fail "start_chat_session failed"
fi
[ -n "$SESSION_ID" ] && [ "$SESSION_ID" != null ] || fail "no session id"
echo "session: $SESSION_ID"

# post_turn <client_turn_id> <message>: writes $TMP/body, sets HTTP_CODE
post_turn() {
  local payload
  payload=$(jq -n --arg s "$SESSION_ID" --arg m "$2" --arg c "$1" \
    '{session_id:$s, message:$m, client_turn_id:$c}')
  HTTP_CODE=$(curl -sS -N -o "$TMP/body" -w '%{http_code}' --max-time 120 \
    -X POST "$BASE/functions/v1/chat" \
    -H "apikey: $SUPABASE_ANON_KEY" -H "Authorization: Bearer $TEST_USER_JWT" \
    -H 'Content-Type: application/json' -d "$payload") || fail "chat request failed"
}

events() { grep '^event: ' "$TMP/body" | sed 's/^event: //' | tr -d '\r'; }

# --- 1. first turn: event order
TURN1=$(new_uuid)
post_turn "$TURN1" "Hello, who are you?"
[ "$HTTP_CODE" = 200 ] || fail "first turn returned HTTP $HTTP_CODE: $(head -c 300 "$TMP/body")"
ev=$(events | tr '\n' ' ')
echo "events: $ev"
first=$(events | head -n1)
last=$(events | tail -n1)
[ "$first" = turn_started ] || fail "first event is '$first', expected turn_started"
[ "$last" = turn_completed ] || fail "last event is '$last', expected turn_completed"
[ "$(events | grep -c '^segment_delta$')" -ge 1 ] || fail "no segment_delta event"
[ "$(events | grep -c '^turn_started$')" = 1 ] || fail "expected exactly one turn_started"
[ "$(events | grep -c '^turn_completed$')" = 1 ] || fail "expected exactly one turn_completed"
# between them: segment_delta events and at most one mood, after the first delta
bad=$(events | sed '1d;$d' | grep -v -E '^(segment_delta|mood)$' || true)
[ -z "$bad" ] || fail "unexpected events: $bad"
[ "$(events | grep -c '^mood$')" -le 1 ] || fail "more than one mood event"
[ "$(events | sed -n '2p')" = segment_delta ] || fail "second event is not segment_delta (mood before any delta?)"
echo "PASS event order"

# --- 2. replay creates no second assistant message
count_assistant() {
  svc GET "chat_messages?select=id&turn_id=eq.$1&role=eq.assistant" -f | jq 'length'
}
TURN_ID=$(grep -A1 '^event: turn_started' "$TMP/body" | grep '^data:' | head -n1 | sed 's/^data: //' | jq -r '.turn_id')
[ -n "$TURN_ID" ] && [ "$TURN_ID" != null ] || fail "could not read turn_id"
before=$(count_assistant "$TURN_ID")
[ "$before" = 1 ] || fail "expected 1 assistant message after first turn, found $before"
post_turn "$TURN1" "Hello, who are you?"
[ "$HTTP_CODE" = 200 ] || fail "replay returned HTTP $HTTP_CODE"
[ "$(events | tail -n1)" = turn_completed ] || fail "replay did not end with turn_completed"
after=$(count_assistant "$TURN_ID")
[ "$after" = 1 ] || fail "replay left $after assistant messages, expected 1"
echo "PASS replay"

# --- 3. daily cap: cap := turns already used today (UTC), then one more turn
USER_ID=$(curl -sS -f "$BASE/auth/v1/user" -H "apikey: $SUPABASE_ANON_KEY" \
  -H "Authorization: Bearer $TEST_USER_JWT" | jq -r '.id') || fail "could not resolve test user"
[ -n "${USER_ID:-}" ] && [ "$USER_ID" != null ] || fail "could not resolve test user id"
DAY_START=$(date -u +%Y-%m-%dT00:00:00Z)
FIVE_MIN_AGO=$(date -u -d '5 minutes ago' +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -v-5M +%Y-%m-%dT%H:%M:%SZ)
used=$(svc GET "chat_turns?select=id&user_id=eq.$USER_ID&created_at=gte.$DAY_START&or=(status.eq.completed,and(status.eq.pending,created_at.gt.$FIVE_MIN_AGO))" -f | jq 'length')
echo "turns used today: $used"
set_cap "$used" || fail "could not set max_turns_per_day"
post_turn "$(new_uuid)" "One more, please."
[ "$HTTP_CODE" = 429 ] || fail "over-cap turn returned HTTP $HTTP_CODE, expected 429"
grep -q 'daily_chat_limit_reached' "$TMP/body" || fail "429 body lacks daily_chat_limit_reached"
echo "PASS daily cap"

echo "ALL PASS"
