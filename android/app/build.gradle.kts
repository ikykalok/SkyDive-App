plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun readRootVersion(): String {
    val vf = rootProject.file("../VERSION")
    return if (vf.exists()) vf.readText().trim().ifEmpty { "1.0.0" } else "1.0.0"
}

fun semverToVersionCode(version: String): Int {
    val parts = version.removePrefix("v").substringBefore("-").split(".")
    val major = parts.getOrNull(0)?.toIntOrNull() ?: 1
    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
    return (major * 1_000_000) + (minor * 10_000) + (patch * 100)
}

val resolvedVersionName: String =
    (project.findProperty("skydiveVersionName") as? String)?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("versionName") as? String)?.takeIf { it.isNotBlank() }
        ?: readRootVersion()

val resolvedVersionCode: Int =
    (project.findProperty("skydiveVersionCode") as? String)?.toIntOrNull()
        ?: (project.findProperty("versionCode") as? String)?.toIntOrNull()
        ?: semverToVersionCode(resolvedVersionName)

val ksPath: String? =
    (project.findProperty("skydiveKeystoreFile") as? String)?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
        ?: System.getenv("SKYDIVE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

val ksPassword: String? =
    (project.findProperty("skydiveKeystorePassword") as? String)?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
        ?: System.getenv("SKYDIVE_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }

val ksAlias: String? =
    (project.findProperty("skydiveKeyAlias") as? String)?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
        ?: System.getenv("SKYDIVE_KEY_ALIAS")?.takeIf { it.isNotBlank() }

val ksKeyPassword: String? =
    (project.findProperty("skydiveKeyPassword") as? String)?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
        ?: System.getenv("SKYDIVE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }

val hasCompleteReleaseSigning =
    !ksPath.isNullOrBlank() &&
        file(ksPath).exists() &&
        !ksPassword.isNullOrBlank() &&
        !ksAlias.isNullOrBlank() &&
        !ksKeyPassword.isNullOrBlank()

val requireReleaseSigning =
    ((project.findProperty("requireReleaseSigning") as? String)?.equals("true", ignoreCase = true) == true) ||
        System.getenv("REQUIRE_RELEASE_SIGNING") == "true"

if (requireReleaseSigning && !hasCompleteReleaseSigning) {
    throw GradleException(
        "STRICT SIGNING ERROR: Release build requires all 4 permanent signing credentials " +
            "(KEYSTORE_FILE, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD). " +
            "Refusing to fall back to a random or debug keystore so in-place updates never break."
    )
}

android {
    namespace = "com.ikykalok.skydive"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ikykalok.SkyDive"
        minSdk = 26
        targetSdk = 35
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (hasCompleteReleaseSigning) {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasCompleteReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isDebuggable = true
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.security.crypto)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.mlkit.text.latin)
    implementation(libs.mlkit.text.devanagari)
    implementation(libs.androidx.dynamicanimation)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
