# ffmpeg-kit: libffmpegkit.so calls static methods and reads fields by name
# (log/statistics callbacks, SAF open/close, session classes). Keep all of it.
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.**

# Native method names must stay as they are.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Readable stack traces in the run log / crash card.
-keepattributes SourceFile,LineNumberTable
