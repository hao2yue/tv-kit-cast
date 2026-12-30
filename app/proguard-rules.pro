# Keep stacktraces readable for USB-only TV diagnostics
-keepattributes SourceFile,LineNumberTable
-keep class com.kitcast.tv.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
