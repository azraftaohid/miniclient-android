#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_SERIAL="${1:?Usage: check-device.sh <serial> [fully.qualified.TestClass]}"
./gradlew :app:connectedDebugAndroidTest ${2:+-Pandroid.testInstrumentationRunnerArguments.class="$2"}
