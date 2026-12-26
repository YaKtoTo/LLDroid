# LLDroid R8/ProGuard rules for release builds.
#
# The debug build is not minified; these rules only affect assembleRelease
# (and any build type with isMinifyEnabled = true).

# Readable crash stack traces without leaking local file paths.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kotlin metadata and annotations used by AndroidX/OkHttp/Shizuku.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# JNI: native methods must keep their names and declaring classes.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Tesseract4Android + Leptonica JNI bindings (used for on-device OCR).
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
-dontwarn com.googlecode.tesseract.android.**
-dontwarn com.googlecode.leptonica.android.**

# Shizuku API/provider, including its reflective binder helpers.
-keep class rikka.shizuku.** { *; }
-keep class dev.rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn dev.rikka.shizuku.**

# Local AIDL interface used for the Shizuku UserService shell bridge.
-keep interface com.lldroid.agent.IExecCallback { *; }
-keep class com.lldroid.agent.IExecCallback$Stub { *; }
-keep class com.lldroid.agent.IExecCallback$Stub$Proxy { *; }
-keep interface com.lldroid.agent.IShellService { *; }
-keep class com.lldroid.agent.IShellService$Stub { *; }
-keep class com.lldroid.agent.IShellService$Stub$Proxy { *; }
-keep class com.lldroid.agent.ShellService { *; }

# OkHttp optional TLS providers and platform integration (not bundled).
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# org.json is provided by the platform and by the bundled org.json artifact.
-keep class org.json.** { *; }

# Jsoup parses HTML with direct calls; keep its public API for reflection-free
# usage and silence optional dependency warnings.
-dontwarn org.jsoup.**
