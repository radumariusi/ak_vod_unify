# R8 pentru release: elimină codul și resursele nefolosite, optimizează Compose/coroutines, păstrând numele claselor pentru jurnale lizibile.
-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# WorkManager workers (instanțiați prin reflecție de AndroidX WorkManager).
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Room (bază de date, entități și DAO-uri).
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Hilt @EntryPoint (accesate din ContentProvider / Workers prin EntryPointAccessors).
-keep @dagger.hilt.EntryPoint interface * { *; }

# kotlinx.serialization (păstrăm câmpurile, constructorii de deserializare, Companion, serializer() și enum-urile, permițând R8 să optimizeze metodele).
-keep,includedescriptorclasses @kotlinx.serialization.Serializable class ro.ak.vodunify.** {
    <fields>;
    public <init>(...);
}
-keepclassmembers class ro.ak.vodunify.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class ro.ak.vodunify.**$*serializer { *; }
-keepclassmembers enum ro.ak.vodunify.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class ** { kotlinx.serialization.KSerializer serializer(...); }

# Avertismente de clase opționale ale bibliotecilor
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
