#!/usr/bin/env bash
# Android APK. Run inside nix-shell.
#   scripts/build-android.sh           -> android/app/build/outputs/apk/debug/app-debug.apk
#   scripts/build-android.sh release   -> android/app/build/outputs/apk/release/app-release.apk, signed with the
#                                         release key when FPVDROID_KEYSTORE is set, else with the debug key
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
type=${1:-debug}
case $type in
  debug) task=assembleDebug ;;
  debug-unsigned) task=assembleDebugUnsigned ;;
  release) task=assembleRelease ;;
  *) echo "usage: $0 [debug|debug-unsigned|release]" >&2; exit 2 ;;
esac
cd "$ROOT/android" && gradle --no-daemon -q "$task"
output_type=$type
[[ "$type" == "debug-unsigned" ]] && output_type=debugUnsigned
ls -la "$ROOT/android/app/build/outputs/apk/$output_type/app-$output_type.apk"
