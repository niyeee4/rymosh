#!/bin/bash
# Check the release APK: signature, package, arm64-only, 16 KB alignment.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:?set ANDROID_HOME}"
TOOLS="$SDK/build-tools/35.0.0"
APK="${1:-$ROOT/androidApp/build/outputs/apk/release/androidApp-release.apk}"

"$TOOLS/apksigner" verify --print-certs "$APK" | grep -E 'Signer|SHA-256'
"$TOOLS/aapt" dump badging "$APK" | grep -E "^package:|native-code|sdkVersion|targetSdkVersion"
unzip -l "$APK" | grep 'lib/arm64-v8a' | awk '{print $1, $4}'
"$TOOLS/zipalign" -c -P 16 -v 4 "$APK" | tail -1
ls -lh "$APK"
