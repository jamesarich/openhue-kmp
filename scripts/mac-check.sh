#!/usr/bin/env bash
# Runs ./kotlin on the Mac against a copy of this worktree.
# Usage: scripts/mac-check.sh <kotlin args...>   e.g. scripts/mac-check.sh test -m openhue -p macosArm64
# With OPENHUE_LIVE=1 set locally, the remote run first loads scripts/live-env.sh on the Mac.
# A run whose args contain updateAbi syncs each published module's api/ back.
set -euo pipefail

host="${MAC_HOST:-macbook}"
root="$(git rev-parse --show-toplevel)"
dir="build/openhue-kmp-$(basename "$root")"
cd "$root"

first_launch=0
ssh "$host" xcodebuild -checkFirstLaunchStatus || first_launch=$?
if [ "$first_launch" -eq 255 ]; then
  echo "mac-check: cannot reach $host over ssh" >&2
  exit 255
elif [ "$first_launch" -ne 0 ]; then
  echo "XCODE_FIRST_LAUNCH_REQUIRED: run 'sudo xcodebuild -runFirstLaunch' on the Mac" >&2
  exit 3
fi

qdir=$(printf %q "$dir")
ssh "$host" "mkdir -p $qdir"
rsync -a --delete --exclude build --exclude .kotlin --exclude .claude --exclude .git ./ "$host:$qdir/"

bridge_json="$HOME/.config/openhue-kmp/bridge.json"
if [ -f "$bridge_json" ]; then
  ssh "$host" 'mkdir -p ~/.config/openhue-kmp && chmod 700 ~/.config/openhue-kmp'
  rsync --chmod=F600 "$bridge_json" "$host:.config/openhue-kmp/bridge.json"
fi

live=""
if [ "${OPENHUE_LIVE:-}" = "1" ]; then
  live='live_env=$(scripts/live-env.sh) && eval "$live_env" && '
fi

status=0
ssh "$host" "cd $qdir && ${live}ANDROID_HOME=\${ANDROID_HOME:-\$HOME/Library/Android/sdk} KOTLIN_CLI_NO_WELCOME_BANNER=1 ./kotlin $(printf '%q ' "$@")" || status=$?

case " $* " in
  *" updateAbi "*)
    if [ "$status" -eq 0 ]; then
      for m in $(scripts/library-modules.sh | sed 's/-m //g'); do
        if ssh "$host" "test -d $qdir/$m/api"; then
          mkdir -p "$m/api"
          rsync -a --delete "$host:$qdir/$m/api/" "$m/api/"
          echo "synced $m/api/ from the Mac"
        fi
      done
    fi
    ;;
esac

exit "$status"
