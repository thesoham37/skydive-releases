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
