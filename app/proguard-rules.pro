# Repackage obfuscated classes into a single package and allow R8 cross-package inlining/merging.
-repackageclasses 'o'
-allowaccessmodification

# Keep line numbers and runtime-visible annotations needed by serialization/coroutines/Room/Hilt while stripping compile-time invisible annotations.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeVisibleTypeAnnotations,AnnotationDefault
-renamesourcefileattribute SourceFile

# kotlinx.serialization consumer rules already keep Companion/INSTANCE/serializer conditionally via -if.
-dontnote kotlinx.serialization.AnnotationsKt

# WebView @JavascriptInterface bridges (Emily stage, Daily CD, Plugin runtime, Qishui login)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Room database & generated _Impl reflective instantiation (consumer rules keep live DAO methods).
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class com.songguomusic.app.data.**_Impl { <init>(); }

# OkHttp / Okio / Conscrypt optional platform references
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.StringConcatFactory

# Strip verbose/debug logging in release builds to avoid hot-path string allocations
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Names of the statically registered JNI entry points.
-keep class com.songguomusic.app.ai.StemEngine { native <methods>; }

# SuperLyricApi probes the optional SuperLyric Binder service via platform ServiceManager.
-dontwarn android.os.ServiceManager
