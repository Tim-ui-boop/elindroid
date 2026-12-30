# ElinDroid (based on D2Android / Winlator, MIT / LGPL 2.1)
-dontobfuscate

# Winlator loads native methods by name and native code reads Java fields directly.
-keep class com.winlator.** { *; }
-keep class com.elindroid.** { *; }
-keepclassmembers class * { native <methods>; }

# Unity's player classes (unity-classes.jar) are looked up by libunity through JNI.
-keep class com.unity3d.player.** { *; }
-keep class com.elindroid.nativeunity.** { *; }
