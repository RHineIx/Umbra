plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystorePropertiesFile = file("keystore.properties")
val localSigning = if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.readLines()
        .filter { '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
} else emptyMap()

android {
    namespace = "com.umbra.hooks"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.umbra.hooks"
        minSdk = 26
        targetSdk = 37
        versionCode = project.findProperty("APP_VERSION_CODE")?.toString()?.toInt()
            ?: System.getenv("APP_VERSION_CODE")?.toInt()
            ?: 34200
        versionName = project.findProperty("APP_VERSION_NAME")?.toString()
            ?: System.getenv("APP_VERSION_NAME")
            ?: "3.12.0"

        ndk {
            abiFilters.add("arm64-v8a")
        }
    }

    androidResources {
        localeFilters += "en"
    }

    signingConfigs {
        create("release") {
            val key = file(localSigning["storeFile"]?.takeIf { it.isNotBlank() } ?: "keystore.jks")
            if (key.isFile) {
                storeFile = key
                storePassword = localSigning["storePassword"]?.takeIf { it.isNotBlank() } ?: System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = localSigning["keyAlias"]?.takeIf { it.isNotBlank() } ?: System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = localSigning["keyPassword"]?.takeIf { it.isNotBlank() } ?: System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (signingConfigs.getByName("release").storeFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "**/attach_hotagent.dll"
            excludes += "LICENSE.txt"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.material) // TabLayout used by Grafika
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.animation)
    compileOnly(libs.androidx.compose.ui.tooling.preview) // @Preview only; not needed at runtime
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidsvg)
    implementation(libs.zxing.core)

    // Lifecycle, ViewModel, and Activity KTX for Clean Architecture
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.dexkit)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
