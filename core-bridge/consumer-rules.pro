-keep class com.sun.jna.** { *; }
-keep interface * extends com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep interface * extends com.sun.jna.Callback { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class * extends com.sun.jna.Structure {
    <fields>;
    <init>(...);
}
-keepclassmembers class * extends com.sun.jna.Structure {
    <fields>;
    <init>(...);
}
-dontwarn com.sun.jna.**
