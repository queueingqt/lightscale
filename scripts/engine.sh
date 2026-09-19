#!/usr/bin/env bash
# Builds, tests and publishes the embedded tailnet engine.
#
#   scripts/engine.sh test      run the engine's tests, with the race detector
#   scripts/engine.sh build     build the Android library (arm64)
#   scripts/engine.sh publish   build, then install into the local Maven repository
#
# Needs Go, gomobile (go install golang.org/x/mobile/cmd/gomobile) and an Android
# NDK. ANDROID_HOME (or ANDROID_SDK_ROOT) must point at the Android SDK.
# ANDROID_NDK_HOME may name a specific NDK; otherwise the newest one under the SDK
# is used. MAVEN_LOCAL_REPO overrides the local Maven repository location.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
engine="$root/engine"
version="$(tr -d '[:space:]' < "$engine/VERSION")"
group="local.tsengine"
artifact="tsengine"

die() { echo "error: $*" >&2; exit 1; }

ensure_ndk() {
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [ -n "$sdk" ] || die "set ANDROID_HOME to the Android SDK"
  if [ -z "${ANDROID_NDK_HOME:-}" ]; then
    local newest
    newest="$(ls -1 "$sdk/ndk" 2>/dev/null | sort -V | tail -1 || true)"
    [ -n "$newest" ] || die "no NDK found under $sdk/ndk"
    export ANDROID_NDK_HOME="$sdk/ndk/$newest"
  fi
  export ANDROID_HOME="$sdk"
}

cmd_test() {
  (cd "$engine" && go test -race -count=1 ./...)
}

cmd_build() {
  ensure_ndk
  mkdir -p "$engine/build"
  (cd "$engine" && gomobile bind \
    -target=android/arm64 -androidapi 34 \
    -trimpath -ldflags="-s -w" \
    -o "build/$artifact.aar" .)
  echo "built $engine/build/$artifact.aar"
}

cmd_publish() {
  cmd_build
  local repo="${MAVEN_LOCAL_REPO:-$HOME/.m2/repository}"
  local dest="$repo/$(printf '%s' "$group" | tr . /)/$artifact/$version"
  mkdir -p "$dest"
  cp "$engine/build/$artifact.aar" "$dest/$artifact-$version.aar"
  cat > "$dest/$artifact-$version.pom" <<EOF
<project>
  <modelVersion>4.0.0</modelVersion>
  <groupId>$group</groupId>
  <artifactId>$artifact</artifactId>
  <version>$version</version>
  <packaging>aar</packaging>
</project>
EOF
  echo "published $group:$artifact:$version to $dest"
}

case "${1:-}" in
  test) cmd_test ;;
  build) cmd_build ;;
  publish) cmd_publish ;;
  *) sed -n '2,11p' "${BASH_SOURCE[0]}"; exit 2 ;;
esac
