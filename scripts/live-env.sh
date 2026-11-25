#!/usr/bin/env bash
# Prints export lines for the live-test environment, read from ~/.config/openhue-kmp/bridge.json.
# Usage: eval "$(scripts/live-env.sh)"
# Also exports the SIMCTL_CHILD_ variants, which the iOS simulator passes to the test process.
set -euo pipefail

file="${OPENHUE_BRIDGE_JSON:-$HOME/.config/openhue-kmp/bridge.json}"
[ -f "$file" ] || { echo "live-env: $file not found" >&2; exit 1; }

field() {
  local v
  if command -v jq >/dev/null 2>&1; then
    v=$(jq -er --arg k "$1" '.[$k] // empty' "$file") || v=""
  else
    v=$(plutil -extract "$1" raw -o - "$file" 2>/dev/null) || v=""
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
