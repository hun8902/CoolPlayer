#!/bin/bash
set -eu
RESOURCES_DIR="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH"
mkdir -p "$RESOURCES_DIR"
if [[ -n "${STUDIO_PYTHON:-}" && -x "$STUDIO_PYTHON" ]]; then
  printf '%s' "$STUDIO_PYTHON" > "$RESOURCES_DIR/StudioPython.txt"
else
  : > "$RESOURCES_DIR/StudioPython.txt"
fi
for asset in party.html coolplayer-ai.py desk.py yamnet.tflite yamnet_labels.txt yamnet-LICENSE.txt; do
  install -m 644 "$SRCROOT/scripts/$asset" "$RESOURCES_DIR/$asset"
done
# These files belong to this phase. A previous build may have used different tools.
for file in "$RESOURCES_DIR"/ffmpeg "$RESOURCES_DIR"/ffprobe "$RESOURCES_DIR"/*.dylib "$RESOURCES_DIR"/FFmpeg-*; do
  if [[ -f "$file" ]]; then rm -f "$file"; fi
done
tools="$SRCROOT/build/mac-tools-23"
if [[ -x "$tools/ffmpeg" && -x "$tools/ffprobe" ]]; then
  for tool in ffmpeg ffprobe; do
    cp "$tools/$tool" "$RESOURCES_DIR/$tool"
    codesign --force --sign - "$RESOURCES_DIR/$tool"
  done
  cp "$tools/COPYING.LGPLv2.1" "$RESOURCES_DIR/FFmpeg-COPYING.LGPLv2.1"
  cp "$tools"/LAME-*.txt "$RESOURCES_DIR/"
  cp "$tools/LICENSE.md" "$RESOURCES_DIR/FFmpeg-LICENSE.md"
  install -m 644 "$SRCROOT/scripts/build-mac-tools.sh" "$RESOURCES_DIR/FFmpeg-build.txt"
  exit 0
fi

# Allow development builds on machines using Homebrew.
find_tool() {
  TOOL_NAME="$1"
  for CANDIDATE in "/opt/homebrew/bin/$TOOL_NAME" "/usr/local/bin/$TOOL_NAME"; do
    if [ -x "$CANDIDATE" ]; then
      echo "$CANDIDATE"
      return 0
    fi
  done
  command -v "$TOOL_NAME" 2>/dev/null || true
}

is_system_dependency() {
  DEPENDENCY="$1"
  case "$DEPENDENCY" in
    ""|@*|/System/*|/usr/lib/*)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

copy_dependencies_for() {
  SOURCE_FILE="$1"
  otool -L "$SOURCE_FILE" | tail -n +2 | awk '{print $1}' | while read -r DEPENDENCY; do
    if is_system_dependency "$DEPENDENCY"; then
      continue
    fi

    if [ ! -f "$DEPENDENCY" ]; then
      echo "error: dependency not found: $DEPENDENCY"
      exit 1
    fi

    BASENAME="$(basename "$DEPENDENCY")"
    DESTINATION="$RESOURCES_DIR/$BASENAME"

    if [ ! -f "$DESTINATION" ]; then
      cp "$DEPENDENCY" "$DESTINATION"
      chmod 755 "$DESTINATION"
      /usr/bin/xattr -cr "$DESTINATION" || true
      echo "Bundled dependency $BASENAME"
      copy_dependencies_for "$DESTINATION"
    fi
  done
}

rewrite_load_paths_for() {
  TARGET_FILE="$1"
  otool -L "$TARGET_FILE" | tail -n +2 | awk '{print $1}' | while read -r DEPENDENCY; do
    if is_system_dependency "$DEPENDENCY"; then
      continue
    fi

    BASENAME="$(basename "$DEPENDENCY")"
    install_name_tool -change "$DEPENDENCY" "@loader_path/$BASENAME" "$TARGET_FILE" 2>/dev/null || true
  done

  case "$TARGET_FILE" in
    *.dylib)
      install_name_tool -id "@loader_path/$(basename "$TARGET_FILE")" "$TARGET_FILE" 2>/dev/null || true
      ;;
  esac
}

for TOOL in ffmpeg ffprobe; do
  SOURCE_PATH="$(find_tool "$TOOL")"
  if [ -z "$SOURCE_PATH" ]; then
    echo "warning: $TOOL not found. Install ffmpeg with Homebrew before making a distributable app."
    continue
  fi

  cp "$SOURCE_PATH" "$RESOURCES_DIR/$TOOL"
  chmod 755 "$RESOURCES_DIR/$TOOL"
  /usr/bin/xattr -cr "$RESOURCES_DIR/$TOOL" || true
  echo "Bundled $TOOL from $SOURCE_PATH"
  copy_dependencies_for "$RESOURCES_DIR/$TOOL"
done

for TARGET_FILE in "$RESOURCES_DIR"/ffmpeg "$RESOURCES_DIR"/ffprobe "$RESOURCES_DIR"/*.dylib; do
  if [ -f "$TARGET_FILE" ]; then
    rewrite_load_paths_for "$TARGET_FILE"
  fi
done

for TARGET_FILE in "$RESOURCES_DIR"/ffmpeg "$RESOURCES_DIR"/ffprobe "$RESOURCES_DIR"/*.dylib; do
  if [ -f "$TARGET_FILE" ]; then
    codesign --force --sign - "$TARGET_FILE"
  fi
done
