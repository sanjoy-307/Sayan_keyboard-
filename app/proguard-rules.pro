# LipiAI Production R8 / ProGuard Keep Rules

# Preserve line numbers and source attributes for diagnostics
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# InputMethodService & Core Android Entry Points
-keep public class com.example.SayanApplication { *; }
-keep public class com.example.ime.LipiInputMethodService { *; }
-keep public class com.example.ime.MicPermissionActivity { *; }
-keep public class com.example.MainActivity { *; }

# Keep AndroidX Room Entities, DAOs, and generated database implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keepclassmembers class com.example.data.local.** { *; }

# Keep Firebase AI Logic & App Check serialization / reflection classes
-keepclassmembers class com.example.core.ai.** { *; }
-keepclassmembers class com.example.core.universalvoice.** { *; }
-keepclassmembers class com.example.core.multimodal.** { *; }
-keepclassmembers class com.example.core.language.** { *; }
-keepclassmembers class com.example.core.security.** { *; }
-keepclassmembers class com.example.core.platform.** { *; }
-keep class com.google.firebase.ai.** { *; }
-keep class com.google.firebase.appcheck.** { *; }

# Keep Kotlin Coroutines & Enum values used in DataStore / Room conversions
-keepclassmembers class * extends java.lang.Enum {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**
