plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.radium.inkwell.translationengine"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.radium.inkwell.translationengine"
        minSdk = 30
        targetSdk = 37
        versionCode = 2
        versionName = "2"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    val hasReleaseSigning = !System.getenv("SIGNING_KEYSTORE_PATH").isNullOrBlank()
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(System.getenv("SIGNING_KEYSTORE_PATH"))
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (hasReleaseSigning) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":translation-ipc"))
    implementation(libs.kotlinx.coroutines.android)
    // AAR 对外只有 Kotlin、协程与平台 API。组件没有界面，跳过其传递的 AndroidX 依赖。
    implementation(libs.llama.android) { isTransitive = false }
    testImplementation(libs.junit)
}
