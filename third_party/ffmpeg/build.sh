#!/bin/bash
# Rebuilds app/libs/ffmpeg-decoder.aar: FFmpeg (LGPL 2.1 or later) with only the Dolby Digital (AC-3) and Dolby
# Digital Plus (E-AC-3) decoders, inside the FFmpeg module of androidx Media3 1.4.1.
# Made on Windows with Git Bash. Needs: git, a host gcc, JAVA_HOME (JDK 17 or newer), and in the Android SDK the
# NDK 26.1.10909125 and CMake 3.22.1. Usage: ANDROID_HOME=C:/path/to/Sdk bash build.sh
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_HOME:?set ANDROID_HOME to the Android SDK folder, with forward slashes}
WORK=${WORK:-C:/AndroidProjects/ffmpeg-build}        # no spaces in this path
FFMPEG_COMMIT=573f2b81ebd97da81def2ba762e81b0328547004     # branch release/6.0
MEDIA_COMMIT=c35a9d62baec57118ea898e271ac66819399649b      # tag 1.4.1
NDK=$SDK/ndk/26.1.10909125
# The compilers are found on PATH so no folder of this computer is written into the library.
export PATH="$(cygpath -u "$NDK")/toolchains/llvm/prebuilt/windows-x86_64/bin:$(cygpath -u "$NDK")/prebuilt/windows-x86_64/bin:$PATH"

mkdir -p "$WORK/tmp"; export TMPDIR="$WORK/tmp"
fetch() {   # folder url commit
  [ -d "$WORK/$1/.git" ] || { git init -q "$WORK/$1"; git -C "$WORK/$1" config core.autocrlf false; git -C "$WORK/$1" remote add origin "$2"; }
  git -C "$WORK/$1" cat-file -e "$3^{commit}" 2>/dev/null || git -C "$WORK/$1" fetch -q --depth 1 origin "$3"
  git -C "$WORK/$1" checkout -q "$3"
}
fetch ffmpeg https://github.com/FFmpeg/FFmpeg.git $FFMPEG_COMMIT
fetch media https://github.com/androidx/media.git $MEDIA_COMMIT

cd "$WORK/ffmpeg"
[ ! -f ffbuild/config.mak ] || make distclean >/dev/null
rm -rf android-libs
build() {   # abi arch cpu clang-target extra-options...
  local abi=$1 arch=$2 cpu=$3 target=$4; shift 4
  ./configure --libdir=android-libs/$abi --arch=$arch --cpu=$cpu --enable-cross-compile --target-os=android \
    --host-cc=gcc --cc="clang --target=$target" --cxx="clang++ --target=$target" --ld="clang --target=$target" \
    --nm=llvm-nm --ar=llvm-ar --ranlib=llvm-ranlib --strip=llvm-strip --extra-ldexeflags=-pie \
    --enable-pic --enable-static --disable-shared --disable-doc --disable-programs --disable-everything \
    --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter \
    --disable-symver --enable-swresample --disable-v4l2-m2m --disable-vulkan \
    --enable-decoder=ac3 --enable-decoder=eac3 "$@" > "$WORK/configure-$abi.log" 2>&1
  grep -q '^License: LGPL' "$WORK/configure-$abi.log" || { echo "not an LGPL build"; exit 1; }
  make -j8 > "$WORK/make-$abi.log" 2>&1
  make install-libs >> "$WORK/make-$abi.log" 2>&1
  make clean >> "$WORK/make-$abi.log" 2>&1
  echo "built $abi"
}
build armeabi-v7a arm armv7-a armv7a-linux-androideabi21 --extra-cflags="-march=armv7-a -mfloat-abi=softfp" --extra-ldflags="-Wl,--fix-cortex-a8"
build arm64-v8a aarch64 armv8-a aarch64-linux-android21
build x86 x86 i686 i686-linux-android21 --disable-asm
build x86_64 x86_64 x86-64 x86_64-linux-android21 --disable-asm

M="$WORK/module"
rm -rf "$M"; mkdir -p "$M/src/main/jni"
cp "$HERE/module/settings.gradle.kts" "$HERE/module/build.gradle.kts" "$M/"
cp "$HERE/module/CMakeLists.txt" "$HERE/module/ffmpeg_jni.cc" "$M/src/main/jni/"
cp -r "$WORK/media/libraries/decoder_ffmpeg/src/main/java" "$M/src/main/"
echo '<manifest />' > "$M/src/main/AndroidManifest.xml"
echo "sdk.dir=$SDK" > "$M/local.properties"
echo "android.useAndroidX=true" > "$M/gradle.properties"
"$HERE/../../gradlew" -p "$M" assembleRelease --console=plain -q -PffmpegDir="$WORK/ffmpeg"
mkdir -p "$HERE/../../app/libs"
cp "$M/build/outputs/aar/ffmpeg-decoder-release.aar" "$HERE/../../app/libs/ffmpeg-decoder.aar"
echo "made app/libs/ffmpeg-decoder.aar"
bash "$HERE/pack-source.sh"     # the matching source, to publish with the app
