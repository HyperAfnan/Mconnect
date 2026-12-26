# Preserve source file and line numbers for readable crash stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# kotlinx.serialization runtime & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.desx.model.**$$serializer { *; }
-keepclassmembers class dev.desx.model.** {
    *** Companion;
}
-keepclasseswithmembers class dev.desx.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.desx.pairing.**$$serializer { *; }
-keepclassmembers class dev.desx.pairing.** {
    *** Companion;
}
-keepclasseswithmembers class dev.desx.pairing.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.desx.model.** { *; }

# Keep paired/discovered deck models serialized in encrypted DataStore
-keep class dev.desx.pairing.PairingStoreState { *; }
-keep class dev.desx.pairing.PairedDeck { *; }
-keep class dev.desx.model.DiscoveredDeck { *; }

# Room / WorkManager (R8 full mode strips generated *_Impl constructors on work-runtime 2.9.x)
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class androidx.work.impl.WorkDatabase { *; }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Google Tink (direct AEAD dependency for encrypted DataStore)
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.shaded.protobuf.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.api.client.http.**
-dontwarn org.joda.time.Instant

# OkHttp / Okio optional platform providers
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
