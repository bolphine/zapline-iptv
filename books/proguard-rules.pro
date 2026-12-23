-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# Speech recognition reads these classes' fields from native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }
