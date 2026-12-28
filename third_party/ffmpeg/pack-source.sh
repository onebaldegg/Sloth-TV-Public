#!/bin/bash
# Packs the source that matches app/libs/ffmpeg-decoder.aar, to give out with the app (LGPL): the FFmpeg files that
# were compiled, plus this folder. build.sh runs it after every build.
# Writes ../../../ffmpeg-source/SlothTV-ffmpeg-source.tar.gz (beside the project), or into the folder SOURCE_OUT.
set -eu -o pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
WORK=${WORK:-C:/AndroidProjects/ffmpeg-build}
OUT=${SOURCE_OUT:-$ROOT/../ffmpeg-source}
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$OUT" "$TMP/ffmpeg" "$TMP/third_party/ffmpeg"
# the files as they are on disk, so a change you made to FFmpeg is included (new files: "git add" them first)
git -C "$WORK/ffmpeg" ls-files -z | tar -C "$WORK/ffmpeg" --null -T - -cf - | tar -C "$TMP/ffmpeg" -xf -
cp -r "$HERE/." "$TMP/third_party/ffmpeg/"
tar -C "$TMP" -czf "$TMP/source.tar.gz" ffmpeg third_party
mv "$TMP/source.tar.gz" "$OUT/SlothTV-ffmpeg-source.tar.gz"
echo "made $(cd "$OUT" && pwd)/SlothTV-ffmpeg-source.tar.gz"
