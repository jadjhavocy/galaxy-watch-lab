plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "dev.galaxywatchlab.bridge"
    compileSdk = 34
    // The phone app (:mobile) uses the same applicationId: the Wear Data Layer only delivers messages
    // between apps with the same package name and signing key.
    defaultConfig { applicationId = "dev.galaxywatchlab.bridge"; minSdk = 30; targetSdk = 34; versionCode = 3; versionName = "0.8.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(project(":gesture-core"))
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}
