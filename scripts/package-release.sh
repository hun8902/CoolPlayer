#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${DEVELOPER_DIR:-}" && -d /Applications/Xcode.app/Contents/Developer ]]; then
  export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi
if [[ ! -x build/mac-tools-23/ffmpeg || ! -x build/mac-tools-23/ffprobe ]]; then
  if [[ -f Vendor/ffmpeg-9.0.2.tar.xz ]]; then
    bash scripts/build-mac-tools.sh Vendor/ffmpeg-9.0.2.tar.xz
  fi
fi
xcodebuild -project CoolPlayer.xcodeproj -scheme CoolPlayer \
  -configuration Release -derivedDataPath build \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES build
stage=$(mktemp -d build/package.XXXXXX)
trap 'rm -rf "$stage"' EXIT
app="$stage/Cool Player.app"
/usr/bin/ditto build/Build/Products/Release/CoolPlayer.app "$app"
codesign --verify --deep --strict "$app"
resources="$app/Contents/Resources"
for name in ffmpeg ffprobe; do
  "$resources/$name" -version >/dev/null
done
"$resources/ffmpeg" -hide_banner -encoders 2>/dev/null | grep 'libmp3lame'
for binary in "$resources"/ffmpeg "$resources"/ffprobe "$resources"/*.dylib; do
  [[ -f "$binary" ]] || continue
  codesign --verify --strict "$binary"
  minimum=$(otool -l "$binary" | awk '/ minos / {print $2}')
  if [[ -z "$minimum" ]] || ! awk -v version="$minimum" 'BEGIN {exit !(version+0 <= 14)}'; then
    echo "$binary requires macOS $minimum. Use scripts/build-mac-tools.sh first." >&2
    exit 1
  fi
  if otool -L "$binary" | tail -n +2 | grep -E '^[[:space:]]+/(opt|usr/local|Users)/'; then
    echo "Unbundled dependency in $binary" >&2
    exit 1
  fi
done
/usr/bin/ditto -c -k --sequesterRsrc --keepParent "$app" "$stage/Cool-Player-Mac.zip"
mv "$stage/Cool-Player-Mac.zip" build/Cool-Player-Mac.zip
mkdir -p build/distribution
if [[ -d 'build/distribution/Cool Player.app' ]]; then
  mv 'build/distribution/Cool Player.app' "$stage/previous.app"
fi
mv "$app" 'build/distribution/Cool Player.app'
shasum -a 256 build/Cool-Player-Mac.zip > build/SHA256SUMS.txt
