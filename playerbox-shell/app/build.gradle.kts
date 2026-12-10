plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 编译时可预置云端地址：./gradlew assembleDebug -PboxBaseUrl=http://192.168.1.10:48080
val defaultBaseUrl = (findProperty("boxBaseUrl") as String?) ?: ""

android {
    namespace = "com.moozu.boxshell"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.moozu.boxshell"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "DEFAULT_BASE_URL", "\"" + defaultBaseUrl.replace("\"", "") + "\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // 播放盒核心以源码方式直接编进 App（../../playerbox/src/main/kotlin：纯 Kotlin + org.json，Android 系统自带 org.json）。
    // 不需要先 mvn install / 发布私有 Maven，也不用把 org.json 改成 compileOnly；核心有改动，下次编译自动带上。
    sourceSets["main"].kotlin.srcDir("../../playerbox/src/main/kotlin")

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // 只用 androidx.activity（扫码结果回调）和 zxing 嵌入式扫码（不依赖 Google Play 服务）；播放用系统自带 MediaPlayer
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
    // 本机单元测试：android.jar 里的 org.json 只是空壳，换成同 API 的独立包（排在 android.jar 前面）
    testImplementation("org.json:json:20260814")
}
