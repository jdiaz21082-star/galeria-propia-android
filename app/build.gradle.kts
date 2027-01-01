plugins { id("com.android.application") }

android {
    namespace = "com.galeria.propia"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.galeria.propia.optimizacion"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "0.12.0-clean-folder-grid"
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
