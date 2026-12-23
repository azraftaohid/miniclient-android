#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${MINISERVE_BINS:?Set MINISERVE_BINS=<fork binary>:<upstream binary>. See docs/TARGET_BLUEPRINT.md, section 7.1}"
if [ -x tools/markdown/build.sh ]; then tools/markdown/build.sh --check; fi
./gradlew --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug "$@"
