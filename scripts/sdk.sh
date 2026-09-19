#!/usr/bin/env bash
# Drives a light-sdk checkout to build this tool.
#
#   scripts/sdk.sh prepare   set up the checkout (dev-only edits, see docs/SDK-CONSTRAINTS.md)
#   scripts/sdk.sh sync      copy this tool's sources into the checkout's tool/ module
#   scripts/sdk.sh build     sync, then build the debug APK
#   scripts/sdk.sh test      sync, then run the unit tests
#   scripts/sdk.sh install   install the built APK on the connected device
#
# LIGHT_SDK_SOURCE  a git clone source for the SDK, used only by `prepare` when the
#                   checkout does not exist yet
# TAILSCALE_SDK_DIR the checkout to use (default: a sibling directory of this repo)
# JAVA_HOME         must be a JDK 21; found automatically on macOS when unset
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sdk_dir="${TAILSCALE_SDK_DIR:-$(dirname "$root")/light-sdk-tailscale}"
version="$(tr -d '[:space:]' < "$root/engine/VERSION")"

die() { echo "error: $*" >&2; exit 1; }

require_sdk() {
  [ -f "$sdk_dir/settings.gradle.kts" ] || die "no SDK checkout at $sdk_dir; run: scripts/sdk.sh prepare"
}

use_jdk21() {
  if [ -z "${JAVA_HOME:-}" ]; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null)" || die "JDK 21 not found; set JAVA_HOME"
  fi
  export JAVA_HOME
}

cmd_prepare() {
  if [ ! -d "$sdk_dir" ]; then
    [ -n "${LIGHT_SDK_SOURCE:-}" ] || die "no checkout at $sdk_dir; set LIGHT_SDK_SOURCE to clone one"
    git clone "$LIGHT_SDK_SOURCE" "$sdk_dir"
  fi
  require_sdk
  # Dev-only edits, applied to this checkout and never to the repository:
  # allow the engine's Maven coordinate in the SDK's dependency policy and let
  # Gradle resolve it from the local Maven repository. Idempotent.
  python3 - "$sdk_dir" <<'PY'
import pathlib, re, sys
sdk = pathlib.Path(sys.argv[1])

plugin = sdk / "plugin/src/main/kotlin/com/thelightphone/plugin/LightSdkPlugin.kt"
text = plugin.read_text()
entry = '"local.tsengine:tsengine",'
if entry not in text:
    anchor = '"org.sol4k:utilities",'
    assert anchor in text, "SDK dependency allowlist layout changed"
    text = text.replace(anchor, anchor + "\n            " + entry, 1)
    plugin.write_text(text)

settings = sdk / "settings.gradle.kts"
text = settings.read_text()
if "mavenLocal()" not in text:
    text, n = re.subn(
        r"(dependencyResolutionManagement\s*\{\s*repositories\s*\{)",
        r"\1\n        mavenLocal()",
        text, count=1)
    assert n == 1, "SDK settings layout changed"
    settings.write_text(text)
print("SDK checkout prepared")
PY
}

cmd_sync() {
  require_sdk
  rm -rf "$sdk_dir/tool/src"
  mkdir -p "$sdk_dir/tool"
  cp -R "$root/src" "$sdk_dir/tool/src"
  cp "$root/lighttool.toml" "$sdk_dir/tool/lighttool.toml"
  sed "s/@ENGINE_VERSION@/$version/g" "$root/build.gradle.kts" > "$sdk_dir/tool/build.gradle.kts"
}

gradle_run() {
  use_jdk21
  "$sdk_dir/gradlew" -p "$sdk_dir" "$@"
}

apk_path() {
  find "$sdk_dir/tool/build/outputs/apk/debug" -name '*.apk' 2>/dev/null | head -1
}

case "${1:-}" in
  prepare) cmd_prepare ;;
  sync) cmd_sync ;;
  build) cmd_sync; gradle_run :tool:assembleDebug; echo "apk: $(apk_path)" ;;
  test) cmd_sync; gradle_run :tool:testDebugUnitTest ;;
  install)
    apk="$(apk_path)"; [ -n "$apk" ] || die "no built APK; run: scripts/sdk.sh build"
    adb install -r "$apk" ;;
  *) sed -n '2,15p' "${BASH_SOURCE[0]}"; exit 2 ;;
esac
