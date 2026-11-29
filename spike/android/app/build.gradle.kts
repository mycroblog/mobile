plugins {
    id("com.android.application")
}
android {
    namespace = "dev.mycroblog.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.mycroblog.app"
        minSdk = 31
        targetSdk = 37
    }
}
dependencies {
    implementation("androidx.browser:browser:1.10.0")
    implementation("androidx.activity:activity:1.13.0")
}
