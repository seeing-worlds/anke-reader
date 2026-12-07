import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.anke.reader"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.anke.reader"
        minSdk = 26
        targetSdk = 35
        versionCode = 57
        versionName = "1.0.1"
    }

    // 签名：keystore.properties 若存在就用它签 release；不存在则 release 用 debug 签名，
    // 保证任何时候都能出一个可安装的包。
    signingConfigs {
        create("release") {
            val props = Properties()
            val f = rootProject.file("keystore.properties")
            if (f.exists()) f.inputStream().use { props.load(it) }
            if (props.getProperty("storeFile") != null) {
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (rootProject.file("keystore.properties").exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // JVM 单测里 android.util.Log 之类没有实现，返回默认值就好（1.8.2 起 backfill 里打了诊断日志）
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }

    // 前端直接复用仓库根的 web/：assets 根下就是 index.html / app.js / style.css
    sourceSets["main"].assets.srcDirs("src/main/assets", "../../web")

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.25")
    testImplementation("junit:junit:4.13.2")
    // 单测里 android.jar 的 org.json 是空壳（调用即抛 not mocked），用真实现覆盖
    testImplementation("org.json:json:20240303")
}
