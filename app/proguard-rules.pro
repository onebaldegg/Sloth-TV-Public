# Names are kept as written: crash reports stay readable, and renaming would gain nothing here.
-dontobfuscate
# Annotations only used while compiling, referred to by the encryption library behind the saved login.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# The FFmpeg audio decoder is found by name, and its native code calls back into these classes.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class androidx.media3.decoder.SimpleDecoderOutputBuffer { *; }
-dontwarn org.checkerframework.**
