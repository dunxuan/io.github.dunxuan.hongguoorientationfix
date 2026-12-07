plugins {
    alias(libs.plugins.agp.app)
}

// 发布签名密钥固化在工程内。
// 此前 release 用 signingConfigs["debug"]，即 AGP 默认的 ~/.android/debug.keystore：
// 机器级文件、不在任何仓库里，重装 SDK 或换机后会重新生成，签名漂移将导致
// 已安装用户无法覆盖升级。固化后任意机器构建出的产物签名一致。
val embeddedKeystore = rootProject.file("keystore/debug.keystore")

android {
    namespace = "io.github.dunxuan.hongguoorientationfix"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        minSdk = 26
        targetSdk = 37
        versionCode = 12
        versionName = "2.0.0"
    }

    signingConfigs {
        create("embedded") {
            storeFile = embeddedKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("proguard-rules.pro")
            // keystore 缺失时回退到 AGP 默认 debug 配置，避免 clone 后无法构建
            signingConfig = if (embeddedKeystore.exists()) {
                signingConfigs.getByName("embedded")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "**"
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
}
