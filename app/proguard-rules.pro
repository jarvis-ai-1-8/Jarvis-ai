-keepattributes Signature, InnerClasses, EnclosingMethod, Exceptions, *Annotation*, RuntimeVisibleAnnotations, AnnotationDefault, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class kotlinx.serialization.internal.** { *; }

-keep,includedescriptorclasses class ai.skydive.agent.**$$serializer { *; }
-keepclassmembers class ai.skydive.agent.** {
    *** Companion;
}
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    static ** Companion;
}
-keepclasseswithmembers class ai.skydive.agent.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve @JavascriptInterface bridge methods for Holo HUD WebView under R8
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class ai.skydive.agent.holo.JarvisHoloOverlayManager$HoloJsBridge { *; }

# Keep all JNI native method bindings across dynamic and bundled native libraries
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Google AI Edge LiteRT-LM on-device Qwen/Gemma brain (JNI runtime)
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# Google ML Kit Latin + Devanagari OCR & Subject Segmentation (reflection-loaded registrars)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-dontwarn com.google.mlkit.**

# Strip verbose & debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
