#!/bin/bash
# Build and verify the signed release APK (native + Kotlin).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

"$ROOT/scripts/build-native.sh"

cd "$ROOT"
./gradlew :androidApp:assembleRelease --console=plain
"$ROOT/scripts/check-apk.sh"
