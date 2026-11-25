#!/usr/bin/env bash
# Formats hand-written Kotlin with the IntelliJ IDEA formatter, honoring .editorconfig.
# Usage: scripts/format.sh [--check]
#   --check  dry run: list files that need reformatting and exit 1 if any do
# Runs in docker; set FORMAT_IMAGE to override the image. Generated sources are skipped.
set -euo pipefail

image="${FORMAT_IMAGE:-jetbrains/qodana-jvm-community:2026.3}"
root="$(git rev-parse --show-toplevel)"
cd "$root"

check=0
case "${1:-}" in
  --check) check=1 ;;
  "") ;;
  *) echo "usage: scripts/format.sh [--check]" >&2; exit 2 ;;
esac

files=()
while IFS= read -r f; do
  [ -f "$f" ] && files+=("$f")
done < <(git ls-files --cached --others --exclude-standard -- '*.kt' '*.kts' ':!:openhue/src/generated/**')

if [ "${#files[@]}" -eq 0 ]; then
  echo "format: no Kotlin files"
  exit 0
fi

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

# Runs as the calling user so rewritten files keep their owner; the image's default log path is root-only.
inner='mkdir -p "$HOME" && sed "s#^-Didea.log.path=.*#-Didea.log.path=$HOME/log#" /opt/idea/bin/idea64.vmoptions >"$HOME/idea.vmoptions" && IDEA_VM_OPTIONS="$HOME/idea.vmoptions" exec /opt/idea/bin/format.sh "$@"'

# Usage: run_formatter <extra formatter flags...> -- <files...>; sets status, summary and needs.
run_formatter() {
  local flags=(-allowDefaults)
  while [ "$1" != "--" ]; do flags+=("$1"); shift; done
  shift
  status=0
  docker run --rm \
    --user "$(id -u):$(id -g)" \
    -e HOME=/tmp/home \
    -v "$root:/w" -w /w \
    --entrypoint sh \
    "$image" -c "$inner" format "${flags[@]}" "$@" >"$log" 2>&1 || status=$?
  # The formatter prints "Checking <file>...<verdict>" with no newline between files.
  needs="$(sed 's/Checking /\nChecking /g' "$log" | grep -E '\.\.\.Needs reformatting' | sed -E 's#^Checking /w/(.*)\.\.\.Needs reformatting.*#\1#' || true)"
  summary="$(grep -E 'file\(s\)' "$log" || true)"
  if [ -z "$summary" ]; then
    cat "$log" >&2
    echo "format: formatter did not run (exit $status)" >&2
    exit 1
  fi
}

if [ "$check" -eq 1 ]; then
  run_formatter -dry -- "${files[@]}"
  echo "$summary"
  checked="$(printf '%s\n' "$summary" | sed -nE 's/^([0-9]+) file\(s\) checked.*/\1/p' | head -1)"
  if [ -z "$needs" ] && [ "$status" -ne 0 ]; then
    cat "$log" >&2
    echo "format: formatter exited $status without naming a file to reformat" >&2
    exit 1
  fi
  if [ -n "$checked" ] && [ "$checked" -ne "${#files[@]}" ]; then
    echo "format: the formatter checked $checked of ${#files[@]} files" >&2
    exit 1
  fi
  if [ -n "$needs" ]; then
    echo "needs reformatting (run scripts/format.sh):"
    echo "$needs" | sed 's/^/  /'
    exit 1
  fi
  exit 0
fi

# One pass does not always converge (re-wrapped call arguments move again), so repeat on what is left.
targets=("${files[@]}")
for pass in 1 2 3; do
  run_formatter -- "${targets[@]}"
  [ "$status" -eq 0 ] || { cat "$log" >&2; exit "$status"; }
  [ "$pass" -eq 1 ] && echo "$summary"
  run_formatter -dry -- "${targets[@]}"
  [ -n "$needs" ] || exit 0
  targets=()
  while IFS= read -r f; do targets+=("$f"); done <<<"$needs"
done
echo "format: still unstable after 3 passes:" >&2
echo "$needs" | sed 's/^/  /' >&2
exit 1
