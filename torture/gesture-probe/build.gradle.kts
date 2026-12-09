plugins {
    id("com.android.application") version "9.5.1"
}

android {
    namespace = "com.kilon.avstorture.gestureprobe"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.kilon.avstorture.gestureprobe"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
