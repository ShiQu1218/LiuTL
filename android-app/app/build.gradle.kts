plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Single source of the app version. The release workflow refuses a tag that differs from it.
val appVersionName = "0.2.6"

// MAJOR.MINOR.PATCH -> MMmmpp, so every release tag gets a strictly larger versionCode.
fun versionCodeOf(versionName: String): Int {
    val parts = versionName.split('.').map { it.toIntOrNull() }
    require(parts.size == 3 && parts.all { it != null && it in 0..99 }) {
        "versionName must be MAJOR.MINOR.PATCH with each part in 0..99, got $versionName"
    }
    val (major, minor, patch) = parts.map { requireNotNull(it) }
    return major * 10_000 + minor * 100 + patch
}

// Release signing comes only from the environment (CI secrets or a local shell), never from
// the repository. Without all four values the release APK is built unsigned.
val releaseSigning = listOf(
    "LIUTL_RELEASE_KEYSTORE_FILE",
    "LIUTL_RELEASE_KEYSTORE_PASSWORD",
    "LIUTL_RELEASE_KEY_ALIAS",
    "LIUTL_RELEASE_KEY_PASSWORD",
).associateWith { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }

android {
    namespace = "tw.luitl.noveltranslator"
    compileSdk = 35
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "tw.luitl.noveltranslator"
        minSdk = 26
        targetSdk = 35
        versionCode = versionCodeOf(appVersionName)
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (releaseSigning.values.all { it != null }) {
            create("release") {
                storeFile = file(requireNotNull(releaseSigning.getValue("LIUTL_RELEASE_KEYSTORE_FILE")))
                storePassword = releaseSigning.getValue("LIUTL_RELEASE_KEYSTORE_PASSWORD")
                keyAlias = releaseSigning.getValue("LIUTL_RELEASE_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("LIUTL_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // shortcut: R8 stays off until JNI/serialization keep rules are verified on a device.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // The vendor OpenCL driver (/vendor/lib64/libOpenCL.so) must be the one loaded at runtime.
        jniLibs.excludes += "**/libOpenCL.so"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.webkit)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
