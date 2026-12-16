plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.hwlock"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.hwlock"
        minSdk = 26
        targetSdk = 34
        // Каждая сборка в GitHub Actions получает больший versionCode: номер запуска + 100
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1) + 100
        versionName = "1.0"
    }

    // Постоянный ключ из переменных окружения; без них (локальная сборка) — стандартный debug-ключ
    val keystoreFile = file("release-key.jks")
    val keystorePassword: String? = System.getenv("KEYSTORE_PASSWORD")?.trim()
    val useKeystore = !keystorePassword.isNullOrEmpty() && keystoreFile.exists()

    signingConfigs {
        if (useKeystore) {
            create("persistent") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = (System.getenv("KEY_ALIAS") ?: "focusguard")?.trim()
                keyPassword = (System.getenv("KEY_PASSWORD") ?: keystorePassword)?.trim()
            }
        }
    }

    buildTypes {
        debug {
            if (useKeystore) signingConfig = signingConfigs.getByName("persistent")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (useKeystore) signingConfigs.getByName("persistent") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.navigation:navigation-compose:2.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
