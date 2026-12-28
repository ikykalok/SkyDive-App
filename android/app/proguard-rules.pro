# Bulletproof R8 / ProGuard rules for SkyDive v1.0.2 Release APKs
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
-dontnote kotlinx.serialization.AnnotationsKt

# Kotlinx Serialization (prevent release-only SerializationException crashes!)
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class kotlinx.serialization.** { *** Companion; }
-keep,includedescriptorclasses class com.ikykalok.skydive.**$$serializer { *; }
-keepclassmembers class com.ikykalok.skydive.** { *** Companion; }
-keepclasseswithmembers class com.ikykalok.skydive.** { kotlinx.serialization.KSerializer serializer(...); }
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.ikykalok.skydive.core.config.** { *; }
-keep class com.ikykalok.skydive.core.storage.** { *; }
-keep class com.ikykalok.skydive.core.providers.** { *; }
-keep class com.ikykalok.skydive.core.update.** { *; }
-keep class com.ikykalok.skydive.core.commands.** { *; }
-keep class com.ikykalok.skydive.core.safety.** { *; }
-keep class com.ikykalok.skydive.core.agent.** { *; }

# AndroidX Security Crypto & Google Tink (prevent Keystore crashes in Release!)
-keep class com.google.crypto.tink.** { *; }
-keep class androidx.security.crypto.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# OkHttp, Okio & Coroutines
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Google ML Kit Text Recognition (Latin + Devanagari on-device OCR)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-keep class com.google.android.odml.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.odml.**

# Android Framework Components, Compose, DynamicAnimation & FileProvider
-keep class androidx.dynamicanimation.** { *; }
-keep class androidx.core.content.FileProvider { *; }
-keep class com.ikykalok.skydive.platform.** { *; }
-keep class com.ikykalok.skydive.MainActivity { *; }
-keep class com.ikykalok.skydive.SkyDiveApplication { *; }
