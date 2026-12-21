plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersionName = "1.0.0"
val appVersionCode = 1

// Release signing key. Set these in ~/.gradle/gradle.properties or as environment
// variables (CBZ_KEYSTORE_FILE, ...). Without them the release APK is signed with
// the debug key, which is fine for testing but cannot update a published release.
fun signingValue(name: String): String? =
    (findProperty(name) as String?) ?: System.getenv(name)

val releaseKeystore = signingValue("CBZ_KEYSTORE_FILE")?.let(::file)?.takeIf { it.isFile }

base {
    archivesName.set("cbz-to-pdf-v$appVersionName")
}

android {
    namespace = "com.itzcrynix.cbzconverter"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.itzcrynix.cbzconverter"
        minSdk = 24
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = signingValue("CBZ_KEYSTORE_PASSWORD")
                keyAlias = signingValue("CBZ_KEY_ALIAS")
                keyPassword = signingValue("CBZ_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // PDFBox loads classes by reflection, so code shrinking stays off.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Android port of Apache PDFBox: builds the PDF and writes its metadata
    // (the role Pillow + pypdf play in the Python version).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
