#!/usr/bin/env bash
# Prints export lines for the live-test environment.
# Usage: eval "$(scripts/live-env.sh)"
# Reads ~/.config/openhue-kmp/bridge.json (or $OPENHUE_BRIDGE_JSON), a JSON object with host,
# bridgeId, appKey and an optional clientKey. When that file does not exist it falls back to the
# credential store `./kotlin run -m cli -- pair` fills, $XDG_CONFIG_HOME/openhue-kmp/credentials.json,
# which must then hold exactly one bridge.
# Also exports the SIMCTL_CHILD_ variants, which the iOS simulator passes to the test process.
set -euo pipefail

file="${OPENHUE_BRIDGE_JSON:-$HOME/.config/openhue-kmp/bridge.json}"
store="${XDG_CONFIG_HOME:-$HOME/.config}/openhue-kmp/credentials.json"
if [ ! -f "$file" ]; then
  if [ -z "${OPENHUE_BRIDGE_JSON:-}" ] && [ -f "$store" ]; then
    file="$store"
  else
    echo "live-env: $file not found" >&2
    exit 1
  fi
fi

if command -v jq >/dev/null 2>&1; then
  # A credential store is an array of bridges; bridge.json is one object.
  json=$(jq -c 'if type == "array" then (if length == 1 then .[0] else error("credentials.json must hold exactly one bridge") end) else . end' "$file") ||
    { echo "live-env: cannot read a single bridge from $file" >&2; exit 1; }
elif command -v plutil >/dev/null 2>&1; then
  json=$(cat "$file")
else
  echo "live-env: install jq (or run on macOS, which has plutil)" >&2
  exit 1
fi

field() {
  local v
  if command -v jq >/dev/null 2>&1; then
    v=$(printf '%s' "$json" | jq -er --arg k "$1" '.[$k] // empty') || v=""
  else
    v=$(printf '%s' "$json" | plutil -extract "$1" raw -o - - 2>/dev/null) || v=""
  fi
  [ -n "$v" ] || { echo "live-env: $1 missing from $file" >&2; exit 1; }
  printf '%s' "$v"
}

host=$(field host)
bridge_id=$(field bridgeId)
app_key=$(field appKey)
# Optional: only the Entertainment API needs it.
client_key=$( (field clientKey) 2>/dev/null || true)

emit() {
  printf 'export %s=%q\n' "$1" "$2"
  printf 'export SIMCTL_CHILD_%s=%q\n' "$1" "$2"
}

emit OPENHUE_LIVE 1
emit OPENHUE_BRIDGE_HOST "$host"
emit OPENHUE_BRIDGE_ID "$bridge_id"
emit OPENHUE_APP_KEY "$app_key"
[ -z "$client_key" ] || emit OPENHUE_CLIENT_KEY "$client_key"
