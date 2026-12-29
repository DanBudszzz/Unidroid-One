plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.unidroid"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.unidroid"
        minSdk = 24
        // 34 keeps DexClassLoader + dlopen from app storage working for the engine.
        targetSdk = 34
        versionCode = 47
        versionName = "Alpha 46"
        ndk {
            abiFilters += "arm64-v8a"   // the engine inside is 64-bit
        }
    }

    // the shader translation and the Live2D stand-in
    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    androidResources {
        // the engine is read back as a ZIP: stored as it is, it isn't compressed twice
        noCompress += "apk"
    }

    // Android refuses to update an app that was signed with a different key, and every machine has a debug key of its own.
    System.getenv("UNIDROID_KEYSTORE")?.let { key ->
        signingConfigs.getByName("debug") {
            storeFile = file(key)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    sourceSets.getByName("main").java.srcDir("../tools/android-controls/src/main/java")
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {   // functions that the oldest Android this app is for doesn't have
        checkOnly += "NewApi"
        abortOnError = true
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
    // LZMA for Unity bundles (data.unity3d, AssetBundles)
    implementation("org.tukaani:xz:1.10")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
