#!/bin/bash
# Source https://ffmpeg.org/releases/ffmpeg-9.0.2.tar.xz
# LAME source https://deb.debian.org/debian/pool/main/l/lame/lame_3.100.orig.tar.gz
# Reproduce the standalone Apple Silicon tools used by the macOS release.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${DEVELOPER_DIR:-}" && -d /Applications/Xcode.app/Contents/Developer ]]; then
  export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi
source_archive="${1:-Vendor/ffmpeg-9.0.2.tar.xz}"
if [[ ! -f "$source_archive" ]]; then
  echo "Supply the source archive as the first argument (https://ffmpeg.org/releases/ffmpeg-9.0.2.tar.xz)" >&2
  exit 1
fi
echo "8c3850283eb25fa026482078a04051e0be17347b09ef81a0849bec15a96e002e  $source_archive" | shasum -a 256 -c -
lame_archive="$(dirname "$source_archive")/lame-3.100.tar.gz"
echo "ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e  $lame_archive" | shasum -a 256 -c -
mkdir -p build
scratch=$(mktemp -d "${TMPDIR:-/tmp}/coolplayer-ffmpeg.XXXXXX")
trap 'rm -rf "$scratch"' EXIT
tar -xJf "$source_archive" -C "$scratch"
tar -xzf "$lame_archive" -C "$scratch"
dest="$PWD/build/mac-tools-23"
prefix="$scratch/encoder"
mkdir -p "$dest"
(
  cd "$scratch/lame-3.100"
  export MACOSX_DEPLOYMENT_TARGET=14.0
  CFLAGS="-O2 -mmacosx-version-min=14.0 -Wno-implicit-function-declaration -std=gnu17" ./configure --build=aarch64-apple-darwin --prefix="$prefix" --disable-shared --enable-static --disable-frontend --disable-decoder
  make -j6
  make install
  cp COPYING "$dest/LAME-COPYING.txt"
  cp LICENSE "$dest/LAME-LICENSE.txt"
)
(
  cd "$scratch/ffmpeg-9.0.2"
  export MACOSX_DEPLOYMENT_TARGET=14.0
  ./configure --arch=arm64 --cc=clang --disable-autodetect --enable-zlib --enable-bzlib \
    --disable-debug --disable-doc --disable-ffplay --disable-network \
    --enable-libmp3lame --extra-cflags="-mmacosx-version-min=14.0 -I../encoder/include" --extra-ldflags="-mmacosx-version-min=14.0 -L../encoder/lib"
  make -j8 ffmpeg ffprobe
  cp ffmpeg ffprobe COPYING.LGPLv2.1 LICENSE.md "$dest/"
)
for tool in "$dest"/ffmpeg "$dest"/ffprobe; do
  codesign --force --sign - "$tool"
  "$tool" -version | sed -n "1,3p"
  otool -l "$tool" | grep minos
done
