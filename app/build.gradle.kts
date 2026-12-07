plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.jipipayo.rbn"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.jipipayo.rbnclient"
        minSdk = 26
        targetSdk = 36
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1
        versionName = "0.1.0"
    }

    // CI provides a fixed key so that new builds install over old ones.
    // Without it the default debug key of the machine is used.
    signingConfigs {
        getByName("debug") {
            val keystore = System.getenv("KEYSTORE_FILE")
            if (!keystore.isNullOrEmpty()) {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "rbn"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    // Upload key for Google Play. Without it the release bundle is left unsigned.
    val uploadKeystore = System.getenv("UPLOAD_KEYSTORE_FILE")
    if (!uploadKeystore.isNullOrEmpty()) {
        val upload = signingConfigs.create("upload") {
            storeFile = file(uploadKeystore)
            storePassword = System.getenv("UPLOAD_KEYSTORE_PASSWORD")
            keyAlias = "upload"
            keyPassword = System.getenv("UPLOAD_KEYSTORE_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = upload
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
