plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aimagic.admin"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aimagic.admin"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("appVersionCode").map(String::toInt).orElse(10).get()
        versionName = providers.gradleProperty("appVersionName").orElse("1.3.5").get()
        testInstrumentationRunner = "com.aimagic.admin.AdminFlowRunner"
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.core:core:1.15.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.0.21")
    testImplementation("org.json:json:20240303")
}
