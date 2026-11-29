#!/usr/bin/env bash
# Fails when real Hue credentials or bridge identifiers are in the repo: the working tree (tracked and untracked
# files git does not ignore), every commit reachable from any ref, the stash, and every worktree's HEAD.
#
# It looks for the exact host, bridge id (plain, colon and dash forms, and the MAC derived from it), app key and
# client key in ~/.config/openhue-kmp/bridge.json and the credential store's credentials.json, plus any
# real-looking Hue bridge id (OUI 001788 or ecb5fa followed
# by fffe), Hue MAC address outside test sources, and app key or client key shapes next to their field names.
# It prints where a match is (commit, file, line), never the matched text.
#
# usage: scripts/scan-secrets.sh [--no-bridge-json] [--tree-only]
#   --no-bridge-json  scan only the generic shapes when bridge.json is absent (CI)
#   --tree-only       skip history
# Exit status: 0 clean, 1 matches found, 2 usage or configuration error.
set -euo pipefail

bridge_json="${OPENHUE_BRIDGE_JSON:-$HOME/.config/openhue-kmp/bridge.json}"
credentials_json="${XDG_CONFIG_HOME:-$HOME/.config}/openhue-kmp/credentials.json"
need_bridge_json=1
history=1
for arg in "$@"; do
  case "$arg" in
    --no-bridge-json) need_bridge_json=0 ;;
    --tree-only) history=0 ;;
    *)
      echo "usage: $0 [--no-bridge-json] [--tree-only]" >&2
      exit 2
      ;;
  esac
done

cd "$(git rev-parse --show-toplevel)"

literals=()
if [[ -f "$bridge_json" || -f "$credentials_json" ]]; then
  # A command substitution, not a process substitution, so a file that fails to parse stops the scan.
  values=$(python3 - "$bridge_json" "$credentials_json" <<'PY'
import json, os, sys
entries = []
for path in sys.argv[1:]:
    if os.path.isfile(path):
        data = json.load(open(path))
        entries.extend(data if isinstance(data, list) else [data])
out = set()
for e in entries:
    for key in ("host", "appKey", "clientKey"):
        if e.get(key):
            out.add(e[key])
    bid = (e.get("bridgeId") or "").lower()
    if len(bid) == 16:
        out.add(bid)
        pairs = [bid[i:i + 2] for i in range(0, 16, 2)]
        out.add(":".join(pairs))
        out.add("-".join(pairs))
        if bid[6:10] == "fffe":
            mac = bid[:6] + bid[10:]
            out.add(":".join(mac[i:i + 2] for i in range(0, 12, 2)))
for v in sorted(out):
    print(v)
PY
  )
  while IFS= read -r value; do
    if [[ -n "$value" ]]; then literals+=("$value"); fi
  done <<<"$values"
elif [[ $need_bridge_json -eq 1 ]]; then
  echo "scan-secrets: $bridge_json not found; pass --no-bridge-json to scan only generic shapes" >&2
  exit 2
fi

# Real bridge ids are the MAC with fffe in the middle; the synthetic test ids (0017880000...) never match.
generic='(001788|ecb5fa)fffe[0-9a-f]{6}'
# 40-character app keys and 32-hex client keys next to their field or header names, also in escaped JSON
# (\"username\":\"...\") as Kotlin string fixtures hold it, and app keys in v1 URLs (/api/<key>/).
keys='(username|appkey|app_key|hue-application-key)["'"'"'\\ :=]+[a-z0-9_-]{40}([^a-z0-9_-]|$)|(clientkey|client_key|psk)["'"'"'\\ :=]+[0-9a-f]{32}([^0-9a-f]|$)|/api/[a-z0-9_-]{40}([^a-z0-9_-]|$)'
# Hue MAC addresses; test sources hold deliberate fakes, so they are skipped for this one.
mac='(00:17:88|ec:b5:fa)(:[0-9a-f]{2}){3}'

revs=()
if [[ $history -eq 1 ]]; then
  while IFS= read -r rev; do
    revs+=("$rev")
  done < <(
    {
      git rev-list --all
      git stash list --format=%H 2>/dev/null || true
      git worktree list --porcelain | awk '/^HEAD /{print $2}'
    } | sort -u
  )
fi

hits=0
scratch=$(mktemp)
trap 'rm -f "$scratch"' EXIT

# Runs git grep into $scratch; a git grep error (status above 1) stops the scan instead of reading as clean.
grep_to_scratch() {
  local status=0
  git grep -z -n -I "$@" >"$scratch" || status=$?
  if [[ $status -gt 1 ]]; then
    echo "scan-secrets: git grep failed with status $status" >&2
    exit 2
  fi
}

report() { # label; reads git grep -z output on stdin, prints "label: location:line" without the content
  local label=$1
  while IFS= read -r -d '' location && IFS= read -r -d '' line && IFS= read -r -d $'\n' _; do
    echo "$label: $location:$line"
    hits=$((hits + 1))
  done
}

scan() { # label, grep args...
  local label=$1
  shift
  # Working tree, including untracked files git does not ignore.
  grep_to_scratch --untracked "$@" -- . ':!scripts/scan-secrets.sh'
  report "$label" <"$scratch"
  if [[ ${#revs[@]} -gt 0 ]]; then
    # Revisions go before `--`; after it they would be read as paths and match nothing.
    grep_to_scratch "$@" "${revs[@]}" -- . ':!scripts/scan-secrets.sh'
    report "$label" <"$scratch"
  fi
}

for value in ${literals[@]+"${literals[@]}"}; do
  scan "bridge.json value" -i -F -e "$value"
done
scan "Hue bridge id" -i -E -e "$generic"
scan "Hue key shape" -i -E -e "$keys"
grep_to_scratch --untracked -i -E -e "$mac" -- . ':!scripts/scan-secrets.sh' ':!**/test/**' ':!**/test@*/**'
report "Hue MAC address" <"$scratch"
if [[ ${#revs[@]} -gt 0 ]]; then
  grep_to_scratch -i -E -e "$mac" "${revs[@]}" -- . ':!scripts/scan-secrets.sh' ':!**/test/**' ':!**/test@*/**'
  report "Hue MAC address" <"$scratch"
fi

if [[ $hits -gt 0 ]]; then
  echo "scan-secrets: $hits match(es); remove them, and rewrite history before any push" >&2
  exit 1
fi
echo "scan-secrets: clean (${#literals[@]} bridge.json values, ${#revs[@]} commits)"
