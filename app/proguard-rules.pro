# Agent-VScreen: shrink libraries (icons, compose) but keep every app class as is — many are reached by name
# (Shizuku UserService, app_process entry point, reflection on framework classes, the JNI side of ONNX Runtime).
-dontobfuscate
-keep class com.kilon.agentvscreen.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn org.slf4j.**
# 1.4.0-beta2: ML Kit finds its parts by reflection (component registrars, factories); beta1's shrunk build returned
# null for the text recognizer. Keep ML Kit and its play-services internals whole.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.android.gms.common.internal.** { *; }
-keep class com.google.firebase.components.** { *; }
# WebRTC (live/rtc): its native side looks its Java classes up by name.
# org.jni_zero is part of the same library: without it System.loadLibrary itself kills the process (2.1.1 test builds).
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
# Left out of the library by its authors; only JniZero.setJniClassLoader names it, which nobody calls.
-dontwarn org.jni_zero.JniZeroJni
