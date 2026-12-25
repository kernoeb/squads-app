# The native library looks these up by name when it loads. The AAR ships no rules of its own.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
# Missing from the AAR, and used only by JniZero.setJniClassLoader, which nothing calls.
-dontwarn org.jni_zero.JniZeroJni
