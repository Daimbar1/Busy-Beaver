plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "uk.co.daim.busybeaver"
    compileSdk = 36
    defaultConfig {
        applicationId = "uk.co.daim.busybeaver"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0-local"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }
dependencies { implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0") }
