plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keystorePath: String? = project.findProperty("keystorePath") as String?
val hasKeystore = keystorePath != null && file(keystorePath).exists()

android {
    namespace = "dev.jishu.mihomo"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.jishu.mihomo"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("appVersionCode") ?: "1").toString().toInt()
        // tag 名形如 v1.9.0-android，转成 1.9.0 后再用作 versionName
        versionName = (project.findProperty("appVersionName") ?: "1.0.0").toString()
            .removePrefix("v")
            .removeSuffix("-android")
            .ifBlank { "1.0.0" }
    }

    if (hasKeystore) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = (project.findProperty("keystorePassword") ?: "mihomo").toString()
                keyAlias = (project.findProperty("keyAlias") ?: "mihomo").toString()
                keyPassword = (project.findProperty("keyPassword") ?: "mihomo").toString()
            }
        }
    }

    /**
     * 体积优化：只出 arm64-v8a。
     *
     * 单个架构的 Go 核心 .so 约 25MB，双架构打一起就是 50MB+，而 32 位设备已极少。
     */
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/INDEX.LIST",
            "META-INF/DEPENDENCIES",
            "META-INF/*.kotlin_module",
            "DebugProbesKt.bin",
            "kotlin/**",
        )
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    // 由 gomobile bind 生成的 mihomo 核心（本地 maven 仓库，CI 构建时填充）
    implementation("dev.jishu:mihomocore:1.0.0")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    // ConcurrencyTest 用 runBlocking 验证测速限流语义
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // 扫二维码导入订阅
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.appcompat:appcompat:1.7.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
