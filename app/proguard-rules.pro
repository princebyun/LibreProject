# LibreProject Android Release R8 / ProGuard Rules (ARCHITECTURE.md Section 7.5 & Milestone 7)

# 1. JNI Bridge: Preserve NativeLokBridge external native methods & C++ trampoline callback
-keep class com.libreproject.core.lok.NativeLokBridge {
    native <methods>;
    public void onNativeCallback(java.lang.String, int, int, java.lang.String);
}

# 2. kotlinx.serialization generated serializers & @Serializable models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.libreproject.**$$serializer { *; }
-keepclassmembers class com.libreproject.** {
    *** Companion;
}
-keepclasseswithmembers class com.libreproject.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 3. Room database entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class com.libreproject.core.data.db.** { *; }
-keep @androidx.room.Dao interface com.libreproject.core.data.db.** { *; }

# 4. WorkManager & HiltWorker entry points (WebDavSyncWorker)
-keep class com.libreproject.core.data.WebDavSyncWorker { *; }
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters, ...);
}

# 5. Core domain models & enums referenced across reflection/serialization/IPC boundaries
-keep enum com.libreproject.core.model.** { *; }

# 6. Android Print & Window layout compatibility
-keep class * extends android.print.PrintDocumentAdapter { *; }
-keep class androidx.window.** { *; }
