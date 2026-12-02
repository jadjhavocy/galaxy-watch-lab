plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "dev.galaxywatchlab.phone"
    compileSdk = 34
    // Must match the watch app's applicationId (and signing key) for Wear Data Layer messages.
    defaultConfig { applicationId = "dev.galaxywatchlab.bridge"; minSdk = 26; targetSdk = 34; versionCode = 1; versionName = "0.8.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(project(":gesture-core"))
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}
