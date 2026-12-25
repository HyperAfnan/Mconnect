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

# Keep paired/discovered deck models serialized in EncryptedSharedPreferences
-keep class dev.desx.pairing.PairedDeck { *; }
-keep class dev.desx.pairing.DiscoveredDeck { *; }

# Google Tink (used by androidx.security:security-crypto)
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
