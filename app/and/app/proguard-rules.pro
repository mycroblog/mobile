# What R8 cannot see in the code of the app. The libraries bring their own rules, except where this file says so.

# WebRTC comes without rules: its native library finds these classes and their members by name.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.JniZero {
    static java.lang.Object[] init();
    static void crashIfMultiplexingMisaligned(long, long);
}

# A saved back stack holds the class names of its destinations, and outlives an update of the app: the names must be
# the same in every build.
-keepnames class * implements androidx.navigation3.runtime.NavKey

# Stack traces name the lines, for `retrace` with the mapping of the build.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
