plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseKeystore = rootProject.file("keystore/kitcast.jks")

android {
    namespace = "com.kitcast.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kitcast.tv"
        minSdk = 19
        targetSdk = 34
        versionCode = 4
        versionName = "1.1.1"
        multiDexEnabled = true
    }

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
        create("release") {
            if (releaseKeystore.exists()) {
                storeFile = releaseKeystore
                storePassword = System.getenv("KITCAST_STORE_PASSWORD").takeIf { !it.isNullOrBlank() } ?: "kitcast123"
                keyAlias = System.getenv("KITCAST_KEY_ALIAS").takeIf { !it.isNullOrBlank() } ?: "kitcast"
                keyPassword = System.getenv("KITCAST_KEY_PASSWORD").takeIf { !it.isNullOrBlank() } ?: "kitcast123"
            } else {
                initWith(getByName("debug"))
            }
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += listOf("META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    implementation("androidx.multidex:multidex:2.0.1")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // ExoPlayer 2.19.1 (last release supporting API 16+ / Android 4.4)
    // Intentionally exclude extension-okhttp (which pulls OkHttp 4.x / API 21+)
    implementation("com.google.android.exoplayer:exoplayer-core:2.19.1")
    implementation("com.google.android.exoplayer:exoplayer-hls:2.19.1")
    implementation("com.google.android.exoplayer:exoplayer-dash:2.19.1")
    implementation("com.google.android.exoplayer:exoplayer-ui:2.19.1")

    // OkHttp 3.12.x LTS (official Android 4.4 / API 19 support)
    implementation("com.squareup.okhttp3:okhttp:3.12.13")

    // Pure-Java TLS 1.2/1.3 (AES-GCM / ChaCha20 / ECDSA) for Android 4.4 where system OpenSSL 1.0.1 lacks AEAD ciphers
    implementation("org.bouncycastle:bcprov-jdk15to18:1.78.1")
    implementation("org.bouncycastle:bctls-jdk15to18:1.78.1")

    testImplementation("junit:junit:4.13.2")
}
