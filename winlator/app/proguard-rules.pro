# ElinDroid (based on D2Android / Winlator, MIT / LGPL 2.1)
-dontobfuscate

# Winlator loads native methods by name and native code reads Java fields directly.
-keep class com.winlator.** { *; }
-keep class com.elindroid.** { *; }
-keepclassmembers class * { native <methods>; }

# Keep Compose / Kotlin metadata warnings quiet when minifying release builds.
-dontwarn kotlin.**
-dontwarn kotlinx.coroutines.**

# Unity's player classes (unity-classes.jar) and Android Game SDK helpers are looked up by libunity
# through JNI during JNI_OnLoad and runtime (e.g. bitter.jnibridge.JNIBridge, org.fmod.FMODAudioDevice).
-keep class com.unity3d.player.** { *; }
-keep class bitter.jnibridge.** { *; }
-keep class org.fmod.** { *; }
-keep class com.google.androidgamesdk.** { *; }
-keep class com.elindroid.nativeunity.** { *; }

# Unity's player references Play Asset Delivery classes it only uses when a game ships Android asset
# packs; Elin does not, so they are absent at runtime.
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.play.core.**
