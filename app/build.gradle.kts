plugins {
    id("com.android.application") version "9.4.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10"
}

android {
    namespace = "immo.yamada"
    compileSdk = 37
    defaultConfig {
        applicationId = "immo.yamada"
        minSdk = 33
        targetSdk = 37
        versionCode = 90
        versionName = "1.0.50.20"
    }
    signingConfigs {
        // GitHub Secrets(KEYSTORE_BASE64 등)가 있으면 그 키로, 없으면 디버그 키로 릴리스를 서명한다.
        val storePath = System.getenv("RELEASE_STORE_FILE")
        if (!storePath.isNullOrEmpty()) {
            create("release") {
                storeFile = file(storePath)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            // Xposed 진입 클래스가 지워지지 않도록 난독화·축소는 끈다.
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    compileOnly(files("libs/libxposed-api-102.0.0.jar"))
    implementation("io.github.libxposed:service:102.0.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core:1.18.0")
    implementation("io.github.suqi8.coui.kmp:coui-ui-android:2.1.0")
    implementation("io.github.suqi8.coui.kmp:coui-blur-android:2.1.0")
}
