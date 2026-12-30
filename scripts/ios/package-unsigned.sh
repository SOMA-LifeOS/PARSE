#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."
: "${RUNNER_TEMP:?Set RUNNER_TEMP to an empty output directory}"
work="$(mktemp -d "$RUNNER_TEMP/parse-ios.XXXXXX")"
output="$RUNNER_TEMP/PARSE-unsigned.ipa"
if [[ -e "$output" ]]; then
  echo "Use a new RUNNER_TEMP directory to avoid replacing a previous build." >&2
  exit 1
fi

python3 scripts/ios/check-boundary.py
plutil -lint ios/PARSE/Info.plist
plutil -lint ios/PARSE.xcodeproj/project.pbxproj
xcodebuild -version
xcrun --sdk macosx swiftc -swift-version 5 -parse-as-library \
  -target "$(uname -m)-apple-macosx14.0" \
  ios/PARSE/Core/*.swift ios/Tests/ContractTests.swift -o "$work/ContractTests"
"$work/ContractTests"

xcodebuild -project ios/PARSE.xcodeproj -scheme PARSE \
  -configuration Release -sdk iphoneos -destination 'generic/platform=iOS' \
  -derivedDataPath "$work/DerivedData" \
  ARCHS=arm64 ONLY_ACTIVE_ARCH=NO CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
  COMPILER_INDEX_STORE_ENABLE=NO build

application="$work/DerivedData/Build/Products/Release-iphoneos/PARSE.app"
test -x "$application/PARSE"
xcrun lipo "$application/PARSE" -verify_arch arm64
test "$(xcrun lipo -archs "$application/PARSE")" = arm64
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$application/Info.plist")" = com.pricetrace.receiptocr
if codesign --verify "$application" 2>/dev/null; then
  echo "Unexpected code signature." >&2
  exit 1
fi

mkdir -p "$work/Payload"
ditto --norsrc "$application" "$work/Payload/PARSE.app"
(cd "$work" && /usr/bin/zip -q -X -r "$output" Payload)
python3 scripts/ios/check-boundary.py "$output"
(cd "$RUNNER_TEMP" && shasum -a 256 PARSE-unsigned.ipa > PARSE-unsigned.ipa.sha256)
