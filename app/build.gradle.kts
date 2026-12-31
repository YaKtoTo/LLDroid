import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun releaseOverride(
    envName: String,
    propertyName: String,
    trim: Boolean = true,
): String? {
    val raw = System.getenv(envName)?.takeIf { it.isNotEmpty() }
        ?: findProperty(propertyName)?.toString()?.takeIf { it.isNotEmpty() }
    val value = if (trim) raw?.trim() else raw
    return value?.takeIf { it.isNotEmpty() }
}

// Version defaults stay at the current development values. Release CI (or a
// local signed build) overrides them from the git tag via env vars/properties.
val versionCodeOverride = releaseOverride("LLDROID_VERSION_CODE", "lldroid.versionCode")
val versionNameOverride = releaseOverride("LLDROID_VERSION_NAME", "lldroid.versionName")
val resolvedVersionCode = versionCodeOverride?.let {
    it.toIntOrNull() ?: throw GradleException("LLDROID_VERSION_CODE must be an integer, got: $it")
} ?: 10000000
val resolvedVersionName = versionNameOverride ?: "1.0.0"

// Release signing is opt-in: enabled only when all four values are supplied
// via environment variables or Gradle properties. Secrets are never stored in
// the repository; without them assembleRelease produces an unsigned APK.
val releaseStorePath = releaseOverride("LLDROID_KEYSTORE_PATH", "lldroid.keystore.path")
val releaseStorePassword = releaseOverride(
    "LLDROID_KEYSTORE_PASSWORD",
    "lldroid.keystore.password",
    trim = false,
)
val releaseKeyAlias = releaseOverride("LLDROID_KEY_ALIAS", "lldroid.key.alias")
val releaseKeyPassword = releaseOverride(
    "LLDROID_KEY_PASSWORD",
    "lldroid.key.password",
    trim = false,
)
val anyReleaseSigningValue = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).any { !it.isNullOrEmpty() }
val hasReleaseSigning = !releaseStorePath.isNullOrEmpty() &&
    !releaseStorePassword.isNullOrEmpty() &&
    !releaseKeyAlias.isNullOrEmpty() &&
    !releaseKeyPassword.isNullOrEmpty() &&
    rootProject.file(releaseStorePath).isFile

if (anyReleaseSigningValue && !hasReleaseSigning) {
    throw GradleException(
        "Release signing is partially configured. Set LLDROID_KEYSTORE_PATH, " +
            "LLDROID_KEYSTORE_PASSWORD, LLDROID_KEY_ALIAS, LLDROID_KEY_PASSWORD " +
            "and make sure the keystore file exists.",
    )
}

android {
    namespace = "com.lldroid.agent"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.lldroid.agent"
        minSdk = 29
        targetSdk = 35
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        aidl = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            // PRoot is executed from nativeLibraryDir; Android must extract the
            // lib*.so files instead of leaving them compressed inside the APK.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("org.commonmark:commonmark:0.24.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.24.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.24.0")
    implementation("org.commonmark:commonmark-ext-task-list-items:0.24.0")
    implementation("org.commonmark:commonmark-ext-autolink:0.24.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
