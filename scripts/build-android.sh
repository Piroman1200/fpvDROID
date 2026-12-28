#!/usr/bin/env bash
# Android APK. Run inside nix-shell.
#   scripts/build-android.sh           -> android/app/build/outputs/apk/debug/...
#   scripts/build-android.sh debug-unsigned -> unsigned Debug APK (debugUnsigned variant)
#   scripts/build-android.sh release   -> android/app/build/outputs/apk/release/...
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
type=${1:-debug}
case "$type" in
  debug) task=assembleDebug; variant=debug ;;
  debug-unsigned) task=assembleDebugUnsigned; variant=debugUnsigned ;;
  release) task=assembleRelease; variant=release ;;
  *) echo "usage: $0 [debug|debug-unsigned|release]" >&2; exit 2 ;;
esac
cd "$ROOT/android"
gradle --no-daemon "$task"
# AGP's APK filename can vary with plugin/version/output configuration. Resolve
# the artifact by variant directory instead of assuming app-<variant>.apk.
mapfile -t apks < <(find "$ROOT/android/app/build/outputs/apk/$variant" -maxdepth 2 -type f -name '*.apk' -print 2>/dev/null | sort)
if (( ${#apks[@]} != 1 )); then
  printf 'Expected exactly one APK for variant %s; found %s\n' "$variant" "${#apks[@]}" >&2
  find "$ROOT/android/app/build/outputs/apk" -maxdepth 4 -type f -name '*.apk' -print >&2 || true
  exit 1
fi
printf 'APK_OUTPUT=%s\n' "${apks[0]}"
ls -lh "${apks[0]}"
