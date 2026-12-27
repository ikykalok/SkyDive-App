# Keep SkyDive Kotlinx Serialization, OkHttp, Tink/EncryptedSharedPreferences,
# Compose, FileProvider & Android Services completely intact under R8/ProGuard.
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.ikykalok.skydive.**$$serializer { *; }
-keepclassmembers class com.ikykalok.skydive.** {
    *** Companion;
}
-keepclasseswithmembers class com.ikykalok.skydive.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.ikykalok.skydive.core.config.** { *; }
-keep class com.ikykalok.skydive.core.storage.** { *; }
-keep class com.ikykalok.skydive.core.providers.** { *; }
-keep class com.ikykalok.skydive.core.update.** { *; }

# AndroidX Security Crypto / Tink
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn com.google.errorprone.annotations.**

# OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Android Components & FileProvider
-keep class androidx.core.content.FileProvider { *; }
-keep class com.ikykalok.skydive.platform.** { *; }
-keep class com.ikykalok.skydive.MainActivity { *; }
-keep class com.ikykalok.skydive.SkyDiveApplication { *; }
