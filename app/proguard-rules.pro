# App ProGuard / R8 rules

# --- JNA / UniFFI (core-bridge consumer-rules.pro keeps JNA Library/Callback/Structure) ---
-dontwarn java.awt.**

# --- Kotlinx Serialization (@Serializable navigation routes & data models) ---
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class top.xihale.puremail.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class top.xihale.puremail.** {
    *** Companion;
}
-keepclasseswithmembers @kotlinx.serialization.Serializable class top.xihale.puremail.** {
    kotlinx.serialization.KSerializer serializer(...);
}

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

# --- Strip debug/verbose/info Android logs in release builds (4 = Log.INFO) ---
-maximumremovedandroidloglevel 4

# --- WorkManager (reflection-instantiated ListenableWorker) ---
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# --- Jetpack Glance ActionCallback (reflection-instantiated via zero-arg <init>()) ---
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}
