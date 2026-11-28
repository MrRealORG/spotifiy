# Shizuku binder classes
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# JNI bridge — native method names must survive renaming
-keepclasseswithmembernames class com.spotifiy.music.NativeCore {
    native <methods>;
}
-keep class com.spotifiy.music.NativeCore { *; }

# TensorFlow Lite
-keep class org.tensorflow.** { *; }
-dontwarn org.tensorflow.**

# Don't emit readable names for the rest of the pipeline
-repackageclasses 'z'
-allowaccessmodification
