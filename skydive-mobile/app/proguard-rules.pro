# Keep Kotlinx Serialization generated serializers and metadata
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.soham.skydive.**$$serializer { *; }
-keepclassmembers class com.soham.skydive.** {
    *** Companion;
}
-keepclasseswithmembers class com.soham.skydive.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep native JNI bridge signatures and nested callback interface
-keep class com.soham.skydive.runtime.LlamaCppNativeBridge { *; }
-keep interface com.soham.skydive.runtime.LlamaCppNativeBridge$TokenStreamCallback { *; }
-keep class * implements com.soham.skydive.runtime.LlamaCppNativeBridge$TokenStreamCallback {
    boolean onToken(java.lang.String);
    void onStats(int, int, long, long);
}

# Keep Room generated database implementations
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Keep AndroidX WorkManager worker classes instantiated by reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# OkHttp optional platform warnings (full flavor only)
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# Keep PocketPal, Agent, Marketplace & Action DTOs used with kotlinx.serialization / JSON
-keep class com.soham.skydive.pocketpal.** { *; }
-keep class com.soham.skydive.agent.** { *; }
-keep class com.soham.skydive.marketplace.** { *; }
-keep class com.soham.skydive.actions.** { *; }

# Keep stack trace line numbers clean without exposing debuggable flag
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
