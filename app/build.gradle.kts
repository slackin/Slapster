import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release key is kept outside the project. local.properties says where:
// signing.properties=/path/to/signing.properties
// That file has storeFile (relative to itself), storePassword, keyAlias and keyPassword.
val signingFile = rootProject.file("local.properties").takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) }.getProperty("signing.properties") }
    ?.let(::file)
    ?.takeIf { it.exists() }

android {
    namespace = "io.github.slackin.slapster"
    compileSdk = 37
    // For taking the names of functions out of the FFmpeg decoder.
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "tel.halcyon.slapster"
        minSdk = 26
        targetSdk = 36
        versionCode = 23
        versionName = "1.7.0"
    }

    signingConfigs {
        if (signingFile != null) {
            val signing = Properties().apply { signingFile.inputStream().use(::load) }
            create("release") {
                storeFile = signingFile.resolveSibling(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Google Play wants large apps to be optimized. It also makes Slapster a lot smaller.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Lets Google Play show readable crash reports for the FFmpeg decoder.
            ndk.debugSymbolLevel = "SYMBOL_TABLE"
            // Without the key, the release build still works but isn't signed.
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
        // For everyday use on a device. It installs over the debug build and keeps
        // its data, but runs much faster, which saves a lot of battery.
        create("daily") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        // Tables and texts of encryption methods that file servers don't use.
        resources.excludes += "/org/bouncycastle/pqc/**"
        resources.excludes += "/org/bouncycastle/x509/*.properties"
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)
    // Made by scripts/build-ffmpeg-decoder.sh.
    implementation(files("libs/media3-decoder-ffmpeg.aar"))
    implementation(libs.smbj)
    implementation(libs.smbj.rpc)
    implementation(libs.jsch)

    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
