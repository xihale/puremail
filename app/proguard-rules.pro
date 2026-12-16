# App ProGuard / R8 rules

# --- JNA (used by UniFFI Kotlin bindings) ---
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
    public <init>(...);
}
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

# --- UniFFI generated bindings ---
-keep class uniffi.mail_ffi.** { *; }
-keepclassmembers class uniffi.mail_ffi.** { *; }

# --- Kotlinx Serialization (@Serializable navigation routes & data models) ---
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.soluce.openmailbox.**$$serializer { *; }
-keepclassmembers class com.soluce.openmailbox.** {
    *** Companion;
}
-keepclasseswithmembers class com.soluce.openmailbox.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.soluce.openmailbox.** { *; }

# --- Kotlin Coroutines ---
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-assumenosideeffects class kotlinx.coroutines.debug.** {
    public static boolean isInstalled();
}

# --- Jetpack Compose ---
-keepclassmembers class * {
    @androidx.compose.runtime.Composable <methods>;
}

# --- Room & WorkManager (reflection-instantiated RoomDatabase *_Impl classes & ListenableWorker) ---
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
}
-keep class androidx.work.impl.WorkDatabase_Impl {
    public <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
