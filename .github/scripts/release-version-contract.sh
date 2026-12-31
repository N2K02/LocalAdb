#!/usr/bin/env bash
# Use the standardized experimental label calculated before Gradle, while retaining the
# run-based internal GitHub tag, monotonic versionCode and intentional debug variant suffix.
set -euo pipefail
fail() { echo "::error::Release version contract: $*" >&2; exit 1; }
[[ "$APP" == LocalAdb ]] || fail "Unexpected app name"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]$ ]] || fail "Invalid base version"
[[ "$VERSION_CODE" =~ ^[1-9][0-9]*$ ]] || fail "Missing numeric versionCode"
suffix="${VERSION_SUFFIX:-}"
case "$GITHUB_EVENT_NAME" in
  pull_request)
    [[ "$BUILD_VARIANT" == Debug ]] || fail "Unexpected experimental build type"
    [[ "$suffix" =~ ^-experimental\.[1-9][0-9]{0,4}$ ]] || fail "Missing standardized experimental suffix"
    [[ "$APK_NAME" == "$APP-$VERSION$suffix" ]] || fail "APK filename differs from standardized experimental version"
    [[ "$EXPERIMENTAL_TITLE" == "$APP $VERSION$suffix" ]] || fail "Release title differs from standardized experimental version"
    expected="$VERSION$suffix-debug"
    ;;
  push|workflow_dispatch)
    [[ "$BUILD_VARIANT" == Release && -z "$suffix" ]] || fail "Stable build must not carry experimental or debug suffix"
    [[ "$APK_NAME" == "$APP-$VERSION" ]] || fail "Stable filename differs from version"
    expected="$VERSION"
    ;;
  *) fail "Unsupported event" ;;
esac

case "${1:-expected}" in
  expected) printf '%s\n' "$expected" ;;
  verify|verify-smoke)
    if [[ "$1" == verify-smoke ]]; then expected="$VERSION$suffix"; fi
    package=$(sed -n '/^package: /p' <<< "${2:?Missing aapt badging output}")
    [[ "$package" == *"name='dev.n2k02.localadb'"* ]] || fail "Unexpected package ID in signed APK"
    [[ "$package" == *"versionCode='$VERSION_CODE'"* ]] || fail "Signed APK versionCode differs from allocated versionCode"
    [[ "$package" == *"versionName='$expected'"* ]] || fail "Signed APK versionName differs from $expected"
    echo "Verified $1 APK package + versionName=$expected + versionCode=$VERSION_CODE"
    ;;
  *) fail "Expected expected, verify or verify-smoke" ;;
esac
