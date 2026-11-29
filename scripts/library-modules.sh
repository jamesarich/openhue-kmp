#!/usr/bin/env bash
# Prints the `-m` flags for the published library modules, so that build, release and docs share one
# list. Dropping or adding a published module is a change to this file only.
#   ./kotlin publish mavenLocal $(scripts/library-modules.sh)
set -euo pipefail

# Core: always published.
core=(openhue openhue-credentials openhue-testing)
# Optional: experimental add-ons that depend only on `openhue`. Remove one here to detach it.
optional=(openhue-entertainment openhue-mcp)

flags=()
for module in "${core[@]}" "${optional[@]}"; do
  flags+=(-m "$module")
done
echo "${flags[*]}"
