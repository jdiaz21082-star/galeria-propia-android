plugins { id("com.android.application") }

android {
    namespace = "com.galeria.propia"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.galeria.propia.optimizacion"
        minSdk = 26
        targetSdk = 35
        versionCode = 21
        versionName = "0.13.0-stability-optimization"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
