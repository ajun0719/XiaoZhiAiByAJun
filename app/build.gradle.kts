import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ajun.xiaozhi"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ajun.xiaozhi"
        minSdk = 33
        targetSdk = 37
        versionCode = 11
        versionName = "1.3.2"
    }

    signingConfigs {
        // 自用打包：默认复用 debug 签名，clone 下来就能直接生成可安装的 release APK。
        // 想用自己的正式签名，就在项目根目录建 keystore.properties：
        //   storeFile=/绝对路径/xxx.jks
        //   storePassword=...
        //   keyAlias=...
        //   keyPassword=...
        create("personal") {
            val ksFile = rootProject.file("keystore.properties")
            if (ksFile.exists()) {
                val props = Properties().apply { ksFile.inputStream().use { load(it) } }
                storeFile = rootProject.file(props.getProperty("storeFile", ""))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // 只做裁剪不做混淆：包体明显变小，同时保留类名，
            // 避免 JNI / 反射相关（Porcupine、Opus）出问题。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val personal = signingConfigs.getByName("personal")
            signingConfig = if (personal.storeFile != null) personal else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module"
            )
        }
    }

    androidResources {
        noCompress += listOf("ppn", "onnx")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    // 选这版 BOM：Compose 1.12.1 只要求 compileSdk 37（不需要 37.1 平台），
    // 用 Android Studio 或 CI 拉下来就能直接编译，不用额外装 SDK 小版本。
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 纯 Java 版 Opus 编解码，免 NDK，任何机器 clone 下来都能直接编译
    implementation("io.github.jaredmdobson:concentus:1.0.2")

    // 离线唤醒词（可选功能，需要用户自己填 AccessKey 才启用）
    implementation("ai.picovoice:porcupine-android:4.0.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
