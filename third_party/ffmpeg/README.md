# Dolby Digital sound (FFmpeg)

Many devices, including low-cost tablets, have no decoder for Dolby Digital (AC-3) or Dolby Digital Plus (E-AC-3),
so those channels would play without sound. `app/libs/ffmpeg-decoder.aar` adds one. The app uses the device's own
decoders first and this one only for what they cannot play.

## What is in it
- **FFmpeg**, branch release/6.0, commit `573f2b81ebd97da81def2ba762e81b0328547004`
  (<https://github.com/FFmpeg/FFmpeg>), unmodified, built with only the `ac3` and `eac3` decoders and no GPL or
  non-free parts. License: **LGPL 2.1 or later**, see [COPYING.LGPLv2.1](COPYING.LGPLv2.1). FFmpeg is linked into
  its own library, `libffmpegJNI.so`.
- The FFmpeg module of **androidx Media3 1.4.1** (<https://github.com/androidx/media>), Apache 2.0. `module/`
  holds its `CMakeLists.txt` (one line changed) and `ffmpeg_jni.cc`.

The matching source (that FFmpeg commit plus these build files) is attached to each release at
<https://github.com/onebaldegg/Sloth-TV-Public/releases> as `SlothTV-ffmpeg-source.tar.gz`.

## Rebuild or replace it
`ANDROID_HOME=C:/path/to/Sdk bash build.sh` (see the top of the script for what it needs), then build the app. You
The build also remakes `SlothTV-ffmpeg-source.tar.gz` (`pack-source.sh`), so it matches what was built.
may change FFmpeg and rebuild the app with your own copy.

Dolby formats can be covered by patents in some places. Check before selling an app that includes this.
