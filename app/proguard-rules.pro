# Libraries ship their own consumer rules (Media3, OkHttp, Coil).
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Cast options provider is named only in the manifest meta-data.
-keep class com.zapline.iptv.player.CastOptionsProvider { *; }

# FFmpeg audio decoding is found by name (reflection) and called from native code: keep it intact.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
