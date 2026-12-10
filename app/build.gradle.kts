plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.leoniquin.niqdesktop"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.leoniquin.niqdesktop"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
}
