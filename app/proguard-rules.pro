# WikiEdge R8 rules. None of litertlm-android 0.20.0 or libkiwix 2.7.0 ship consumer rules, so we keep them here.
# Keep readable stack traces for on-device crash diagnostics while stripping debug/verbose logcat calls.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault,MethodParameters,Exceptions
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# ---- LiteRT-LM ----
# JNI: native code calls back into these classes/fields/methods by name (callbacks, Message/Content/ToolCall
# construction, exceptions) and uses gson + kotlin-reflect internally. Keep the whole package unobfuscated.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep interface com.google.ai.edge.litertlm.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
# LiteRT core (litert / litert-gpu / litert-api) JNI entry points.
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litert.**
# litert-api's optional Play AI-pack downloader references the (deliberately excluded) Play/GMS libraries.
-dontwarn com.google.android.play.**
-dontwarn com.google.android.gms.**
-dontwarn androidx.work.**

# @Tool reflection: ReflectionTool uses kotlin-reflect (KFunction.name/parameters/annotations/callBy). That
# needs the class, its methods (incl. synthetic $default for optional params), parameter annotations and the
# kotlin.Metadata annotation (parameter names, optionality, nullability) to survive R8.
-keep class kotlin.Metadata { *; }
-keep class com.dom.wikiedge.zim.WikiToolSet { *; }
-keep class * implements com.google.ai.edge.litertlm.ToolSet { *; }
-keepclassmembers class * {
    @com.google.ai.edge.litertlm.Tool <methods>;
}
-keep class kotlin.reflect.** { *; }
-keep class kotlin.jvm.internal.** { *; }
-dontwarn kotlin.reflect.jvm.internal.**

# gson (used by LiteRT-LM tool JSON schema/arguments).
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**

# ---- libkiwix / libzim ----
# JNI wrappers look up Java classes, fields (native handles) and constructors by name.
-keep class org.kiwix.** { *; }
-keep interface org.kiwix.** { *; }
-dontwarn org.kiwix.**
# ReLinker (used by JNIKiwix to load the .so files)
-keep class com.getkeepsafe.relinker.** { *; }

# ---- ML Kit GenAI Prompt / AICore (lazily initialized ONLY if com.google.android.aicore is present) ----
-keep class com.google.mlkit.genai.** { *; }
-keep interface com.google.mlkit.genai.** { *; }
-keep class com.google.mlkit.common.sdkinternal.MlKitContext { *; }
-dontwarn com.google.mlkit.genai.**

# ---- Jsoup ----
# Entities are loaded from bundled resources (org/jsoup/nodes/entities-*.properties); keep classes so the
# resource lookups relative to them still resolve. Optional deps are not on Android.
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**
-dontwarn org.jspecify.annotations.**
-dontwarn javax.annotation.**
-dontwarn com.google.re2j.**
