# Gson fills these by reflection from the API's JSON: keep their field names.
-keep class com.jachai.app.api.ApiModels { *; }
-keep class com.jachai.app.api.ApiModels$* { *; }
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses

# Retrofit service interface (Retrofit ships most rules; keep generics on the interface methods).
-keep,allowobfuscation interface com.jachai.app.api.ApiService
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

# Workers are created by class name from WorkManager's database.
-keep class * extends androidx.work.ListenableWorker { <init>(...); }

# Room builds each database (ours and WorkManager's) by reflection on the generated *_Impl class's empty
# constructor. Without this, release builds crash at start-up: NoSuchMethodException WorkDatabase_Impl.<init>.
-keep class * extends androidx.room.RoomDatabase { <init>(); }

