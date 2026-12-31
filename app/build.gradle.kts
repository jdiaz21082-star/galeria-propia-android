plugins { id("com.android.application") }

android {
    namespace = "com.galeria.propia"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.galeria.propia.optimizacion"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.9.0-gestures-videos-amoled"
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
