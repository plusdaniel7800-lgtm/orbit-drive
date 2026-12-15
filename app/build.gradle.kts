plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("VERSION_CODE") ?: "1").toInt()
val updateUrl = System.getenv("UPDATE_URL") ?: ""

android {
    namespace = "com.orbit.drive"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.orbit.drive"
        minSdk = 26
        targetSdk = 33
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
    }

    signingConfigs {
        create("orbit") {
            // the key is created by the build (or comes from the repository's secrets); it is never stored in the code
            storeFile = file(System.getenv("KEYSTORE_PATH") ?: "../keystore/orbit.jks")
            storePassword = System.getenv("KEYSTORE_PASS") ?: "android"
            keyAlias = "orbit"
            keyPassword = System.getenv("KEYSTORE_PASS") ?: "android"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("orbit")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("orbit")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.webkit:webkit:1.11.0")
    testImplementation("junit:junit:4.13.2")
}
