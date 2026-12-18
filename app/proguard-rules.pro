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
-keep,includedescriptorclasses class top.xihale.puremail.**$$serializer { *; }
-keepclassmembers class top.xihale.puremail.** {
    *** Companion;
}
-keepclasseswithmembers class top.xihale.puremail.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class top.xihale.puremail.** { *; }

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
# Compose does not invoke @Composable functions via reflection in release builds;
# omitting blanket @Composable keep rules allows R8 to shrink and inline composables.

# --- Strip debug/verbose/info Android logs in release builds ---
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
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

# --- Jetpack Glance ActionCallback (reflection-instantiated via zero-arg <init>()) ---
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}
