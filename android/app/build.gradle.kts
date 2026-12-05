import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.autoledger"
    compileSdk = 36

    defaultConfig {
        applicationId = "cn.personal.autoledger"
        minSdk = 29
        targetSdk = 36
        versionCode = 60
        versionName = "2.2.26"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = file("release.keystore")
            val propsFile = rootProject.file("keystore.properties")
            val ksProps = Properties().apply {
                if (propsFile.exists()) propsFile.inputStream().use { load(it) }
            }
            val sPass = System.getenv("KEYSTORE_PASS") ?: ksProps.getProperty("storePassword")
            val kPass = System.getenv("KEY_PASS") ?: ksProps.getProperty("keyPassword")
            val kAlias = System.getenv("KEY_ALIAS") ?: ksProps.getProperty("keyAlias") ?: "autoledger"
            if (ksFile.exists() && !sPass.isNullOrBlank() && !kPass.isNullOrBlank()) {
                storeFile = ksFile
                storePassword = sPass
                keyAlias = kAlias
                keyPassword = kPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relCfg = signingConfigs.findByName("release")
            signingConfig = if (relCfg?.storeFile?.exists() == true) relCfg else signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    // 离线中文 OCR（Android 11+ 无障碍静默截屏兜底，纯本地不传图）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // 网络与离线补传队列
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
