plugins { id("com.android.application") }

android {
    namespace = "com.galeria.propia"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.galeria.propia.optimizacion"
        minSdk = 26
        targetSdk = 35
        versionCode = 27
        versionName = "0.18.0-otg-native-viewer-performance"
    }
    buildTypes {
        debug {
            // Produce a compact, R8-optimized test APK while retaining debug signing.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.documentfile:documentfile:1.0.1")
}
