# NothingLayer R8 Shrinking Rules
# Keep class/method names readable for LSPosed logs and reflection safety while
# aggressively stripping unused kotlin-stdlib, flatbuffers, and dead code.
-dontobfuscate
-dontwarn kotlin.**
-dontwarn kotlinx.**
-dontwarn org.jetbrains.**
-dontwarn org.luckypray.dexkit.**
-dontwarn com.google.flatbuffers.**
-dontwarn de.robv.android.xposed.**

# LSPosed entry point (assets/xposed_init)
-keep class com.nothing.blurshortcuts.XposedInit { *; }

# AndroidManifest components
-keep class com.nothing.blurshortcuts.SettingsActivity { *; }
-keep class com.nothing.blurshortcuts.PrefsProvider { *; }

# Keep all Xposed hook callbacks (invoked reflectively by LSPosed)
-keep class * extends de.robv.android.xposed.XC_MethodHook { *; }
-keep class * implements de.robv.android.xposed.IXposedHookLoadPackage { *; }

# Keep JNI native methods and classes referenced by libdexkit.so
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class org.luckypray.dexkit.DexKitBridge { *; }
-keep class org.luckypray.dexkit.DexKitBridge$* { *; }
-keep class org.luckypray.dexkit.result.** { *; }
-keep class org.luckypray.dexkit.query.** { *; }
-keep class com.google.flatbuffers.** { *; }

# Keep standard Android Parcelable / enum / View constructors
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
