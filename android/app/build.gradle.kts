import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 版本号单一来源：android/version.properties（改这一个文件即可）
// 本地测试包加 -beta 后缀，和发布版区分：build-apk.bat :app:assembleRelease -Pbeta
// -Pbeta 不带值也生效（空串视为 true），只有显式 false/0 才关掉
val betaProp = project.findProperty("beta")?.toString()
val betaBuild = betaProp != null && betaProp != "false" && betaProp != "0"
val verProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.anke.reader"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.anke.reader"
        minSdk = 26
        targetSdk = 35
        versionCode = verProps.getProperty("versionCode", "1").trim().toInt()
        versionName = verProps.getProperty("versionName", "0.0.0").trim()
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
        debug {
            // 调试服务只在 debug 包里编译+启用（实现在 src/debug/）
            buildConfigField("boolean", "DIAG_SERVER", "true")
            // 用同一个签名：debug 包可以直接覆盖安装正式包，书架数据不丢，便于在真机上排查
            signingConfig = if (rootProject.file("keystore.properties").exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        release {
            buildConfigField("boolean", "DIAG_SERVER", "false")
            // 本地测试包：versionName 带 -beta，产物名也会跟着变成 AnkeReader-v<版本>-beta.apk
            if (betaBuild) versionNameSuffix = "-beta"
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
    // web/ 里带着前端测试（web/tests），那些不该进安装包
    androidResources {
        ignoreAssetsPatterns += "tests"
    }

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
