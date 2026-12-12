plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.batterysleuth"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.batterysleuth"
        minSdk = 28
        targetSdk = 34
        versionCode = 6
        versionName = "2.4"
    }

    // A fixed key so later builds install over this one (personal, sideloaded app).
    signingConfigs {
        create("shared") {
            storeFile = file("sleuth.keystore")
            storePassword = "android"
            keyAlias = "sleuth"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Unit tests run the app's code with Robolectric (no phone or emulator needed):
    //   ./gradlew testDebugUnitTest
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
